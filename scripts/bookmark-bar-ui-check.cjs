const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const executable = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = path.resolve(process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6) || path.join(root, '.workbuddy/bookmark-bar-proof'));
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || '')) {
  throw new Error('Run this GUI acceptance through scripts/run-isolated-desktop.ps1, not on the daily desktop.');
}
const origin = 'https://bookmarks.mica.example.org';
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-bookmarks-ui-'));
const fixture = [
  { title: 'GitHub', url: origin + '/github', time: 1 },
  ...Array.from({ length: 40 }, (_, n) => ({ title: `工作条目 ${n + 1}`, url: `${origin}/work/${n + 1}`, folder: '工作', time: n + 2 })),
  { title: '界面设计与长期项目参考资料', url: origin + '/design', time: 50 },
  ...Array.from({ length: 35 }, (_, n) => ({ title: `参考网站 ${n + 1}`, url: `${origin}/reference/${n + 1}`, time: n + 51 })),
];
fs.writeFileSync(path.join(profile, 'browser.json'), JSON.stringify({ bookmarks: fixture, settings: { theme: 'light', restoreSession: false } }));
fs.mkdirSync(output, { recursive: true });
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
async function until(check, message) {
  const end = Date.now() + 15000;
  while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 80)); }
  throw new Error(message);
}

async function check(app) {
  assert.equal(path.resolve(await app.evaluate(({ app }) => app.getPath('userData'))), profile);
  let chrome = await app.firstWindow(); chrome.setDefaultTimeout(12000);
  const invoke = (action, payload = {}) => chrome.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const snapshot = () => invoke('snapshot');
  const currentUrl = async () => { const state = await snapshot(); return state.tabs.find(tab => tab.id === state.activeId).url; };
  await chrome.getByTestId('bookmark-bar').waitFor();
  await app.evaluate(async ({ BrowserWindow, Menu, session }, origin) => {
    globalThis.bookmarkFixture = { menus: [], choices: [], hold: null };
    Menu.prototype.popup = function(options) {
      const state = globalThis.bookmarkFixture;
      state.menus.push(this.items.map(item => ({ id: item.id, label: item.label })));
      if (state.choices.length) {
        const label = state.choices.shift(), selected = this.items.find(item => item.label === label);
        if (!selected) throw new Error('Synthetic bookmark menu choice missing');
        selected.click(); options.callback?.();
      } else state.hold = { menu: this, callback: options.callback };
    };
    await session.fromPartition('persist:mica-browser-v1').protocol.handle('https', request => {
      if (!request.url.startsWith(origin + '/')) return new Response('', { status: 403 });
      return new Response('<!doctype html><meta charset=utf-8><title>Bookmark fixture</title><style>body{margin:40px;font-family:system-ui;background:#fff;color:#172c25}h1{color:#127b61}p{padding:20px;background:#f0f4f2}</style><h1>Bookmark fixture</h1><p>Native page stays visible while a bookmark menu is open.</p>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
    });
    const win = BrowserWindow.getAllWindows()[0]; win.webContents.setBackgroundThrottling(false);
    win.setMinimumSize(320, 440); win.setBounds({ x: 0, y: 0, width: 1280, height: 820 });
  }, origin);
  const choose = labels => app.evaluate((_, labels) => { globalThis.bookmarkFixture.choices = labels; }, labels);
  const menuHistory = () => app.evaluate(() => globalThis.bookmarkFixture.menus);
  async function layout(width, height, name) {
    await app.evaluate(({ BrowserWindow }, bounds) => (globalThis.bookmarkFixture.layoutWindowId
      ? BrowserWindow.fromId(globalThis.bookmarkFixture.layoutWindowId) : BrowserWindow.getAllWindows()[0]).setBounds(bounds), { x: 0, y: 0, width, height });
    await until(async () => Math.abs((await chrome.evaluate(() => window.innerWidth)) - width) <= 1, 'Window size did not settle');
    await new Promise(resolve => setTimeout(resolve, 180));
    // Capturing requests a compositor frame even on a non-input Windows desktop.
    await chrome.screenshot({ path: path.join(output, name + '.png') });
    const result = await chrome.evaluate(() => {
      const bar = document.querySelector('[data-testid="bookmark-bar"]'), toolbar = document.querySelector('.toolbar'), viewport = document.querySelector('#web-viewport');
      const b = bar.getBoundingClientRect(), t = toolbar.getBoundingClientRect(), v = viewport.getBoundingClientRect();
      const buttons = Array.from(bar.querySelectorAll('.bookmark-bar-track button,.bookmark-bar-manage'));
      return { barTop: b.top, barBottom: b.bottom, toolbarBottom: t.bottom, viewportTop: v.top, width: innerWidth,
        scrollWidth: document.documentElement.scrollWidth,
        clipped: buttons.some(button => { const r = button.getBoundingClientRect(); return r.left < b.left - 1 || r.right > b.right + 1 || r.bottom > b.bottom + 1; }),
        overlapping: buttons.some((button, index) => index > 0 && button.getBoundingClientRect().left < buttons[index - 1].getBoundingClientRect().right - 1),
        minTarget: Math.min(...buttons.map(button => button.getBoundingClientRect().height)),
        trackWidth: bar.querySelector('.bookmark-bar-track').clientWidth,
        measured: Array.from(bar.querySelector('.bookmark-bar-measure').children).slice(0, 12).map(button => button.getBoundingClientRect().width),
        rects: buttons.map(button => { const r = button.getBoundingClientRect(); return { cls: button.className, x: r.x, y: r.y, width: r.width, height: r.height }; }) };
    });
    assert.ok(result.barTop >= result.toolbarBottom - 1 && result.viewportTop >= result.barBottom - 1, 'Bookmark bar overlaps the toolbar or page: ' + JSON.stringify(result));
    assert.ok(!result.clipped && !result.overlapping && result.scrollWidth <= result.width, 'Bookmark items overflow or overlap: ' + JSON.stringify(result));
    return result;
  }
  await layout(1280, 820, 'windows-home');
  assert.equal((await snapshot()).bookmarks.length, fixture.length);
  await chrome.getByTestId('bookmark-bar-overflow').waitFor();
  const first = chrome.getByTestId('bookmark-bar-item').filter({ hasText: 'GitHub' });
  await first.click();
  await until(async () => await currentUrl() === origin + '/github', 'Bookmark did not navigate');
  await until(() => app.evaluate(({webContents}, origin) => webContents.getAllWebContents().some(wc => wc.getURL() === origin + '/github' && !wc.isLoading()), origin), 'Native fixture page did not load');
  await chrome.getByTestId('bookmark-bar-item').filter({ hasText: '工作' }).click();
  await until(() => app.evaluate(() => !!globalThis.bookmarkFixture.hold), 'Native bookmark menu did not open');
  const visible = await app.evaluate(async ({ BrowserWindow, webContents }, origin) => {
    const win = BrowserWindow.getAllWindows()[0], page = webContents.getAllWebContents().find(wc => wc.getURL() === origin + '/github');
    const view = win.contentView.children.find(view => view.webContents === page);
    const capture = await page.capturePage(), bitmap = capture.getBitmap(); let ink = 0;
    for (let i = 0; i < bitmap.length; i += 4) if (bitmap[i] < 210 && bitmap[i + 1] < 210 && bitmap[i + 2] < 210) ink++;
    return { attached: !!view, bounds: view?.getBounds(), ink, png: capture.toPNG().toString('base64') };
  }, origin);
  assert.ok(visible.attached && visible.bounds.width > 200 && visible.bounds.height > 200 && visible.ink > 300, 'Bookmark popup blanked or detached the native page');
  assert.equal(await chrome.getByTestId('bookmark-bar-menu').count(), 0, 'A DOM menu covered the native page');
  fs.writeFileSync(path.join(output, 'native-page-with-menu.png'), Buffer.from(visible.png, 'base64'));
  // A library change while the native menu is pending must invalidate its choice.
  const before = await snapshot();
  await invoke('editBookmark', { tabId: before.activeId, revision: before.bookmarkRevision, url: fixture[0].url, title: 'GitHub updated', folder: '' });
  await app.evaluate(() => {
    const hold = globalThis.bookmarkFixture.hold; globalThis.bookmarkFixture.hold = null;
    hold.menu.items.find(item => item.label === '工作条目 1').click(); hold.callback?.();
  });
  await new Promise(resolve => setTimeout(resolve, 150));
  assert.equal(await currentUrl(), origin + '/github');
  await choose(['下一页', '工作条目 22']);
  await chrome.getByTestId('bookmark-bar-item').filter({ hasText: '工作' }).click();
  await until(async () => await currentUrl() === origin + '/work/22', 'Paginated folder did not open its selected bookmark');
  const tabsBefore = (await snapshot()).tabs.length;
  await choose(['在新标签页打开']);
  await first.click({ button: 'right' });
  await until(async () => (await snapshot()).tabs.length === tabsBefore + 1 && await currentUrl() === origin + '/github', 'Bookmark context menu did not open a new tab');
  await layout(720, 720, 'windows-narrow');
  await choose(['下一页']);
  await chrome.getByTestId('bookmark-bar-overflow').click();
  await until(() => app.evaluate(() => !!globalThis.bookmarkFixture.hold), 'Overflow pagination did not reach its next page');
  const menus = await menuHistory();
  assert.ok(menus.every(menu => menu.length <= 24));
  assert.ok(menus.at(-1).some(item => item.label === '上一页'));
  await app.evaluate(() => { const hold = globalThis.bookmarkFixture.hold; globalThis.bookmarkFixture.hold = null; hold.callback?.(); });
  await chrome.getByTestId('bookmark-bar-manage').click();
  await chrome.getByTestId('panel-page').waitFor();
  assert.ok(await chrome.getByTestId('library-new-folder').isVisible());
  await chrome.getByTestId('bookmark-bar-item').first().click();
  await chrome.getByTestId('panel-page').waitFor({ state: 'hidden' });
  await chrome.getByTestId('bookmark-bar-item').first().focus();
  await chrome.keyboard.press('Control+Shift+B');
  await chrome.getByTestId('bookmark-bar').waitFor({ state: 'hidden' });
  assert.equal((await snapshot()).settings.bookmarkBar, false);
  await invoke('settings', { bookmarkBar: true });
  await chrome.getByTestId('bookmark-bar').waitFor();
  // Android rendering only: native Android acceptance remains a separate device check.
  const android = await snapshot(); android.platform = 'android';
  android.tabs = [{ id: 'layout-home', title: '新标签页', url: 'mica://newtab' }]; android.activeId = 'layout-home';
  const layoutFile = path.join(profile, 'layout-fixture.json'); fs.writeFileSync(layoutFile, JSON.stringify(android));
  const ready = app.waitForEvent('window');
  ready.catch(() => {});
  await app.evaluate(async ({ app, BrowserWindow }, fixture) => {
    BrowserWindow.getAllWindows()[0].hide();
    const win = new BrowserWindow({ width: 390, height: 844, minWidth: 320, minHeight: 440, frame: false, show: false,
      webPreferences: { preload: fixture.preload, nodeIntegration: false, contextIsolation: true, sandbox: false,
        backgroundThrottling: false, additionalArguments: ['--mica-layout-fixture=' + fixture.file] } });
    globalThis.bookmarkFixture.layoutWindowId = win.id;
    await win.loadFile(app.getAppPath() + '/dist/index.html'); win.showInactive();
  }, { preload: path.join(root, 'scripts/bookmark-layout-preload.cjs'), file: layoutFile });
  chrome = await ready; chrome.setDefaultTimeout(12000);
  await until(() => chrome.locator('.platform-android').count(), 'Android layout snapshot was not rendered');
  for (const [width, height, name] of [[390, 844, 'android-phone'], [820, 1180, 'android-portrait'], [1180, 820, 'android-landscape']]) {
    const result = await layout(width, height, name); assert.ok(result.minTarget >= 48, 'Android bookmark target too small: ' + JSON.stringify(result));
  }
  const asar = executable && path.join(path.dirname(path.resolve(executable)), 'resources/app.asar');
  fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ version: await app.evaluate(({app}) => app.getVersion()),
    executable: executable ? path.resolve(executable) : 'source',
    asarSha256: asar ? crypto.createHash('sha256').update(fs.readFileSync(asar)).digest('hex') : null,
    bookmarks: fixture.length, windowsNativeChecks: true, androidLayoutOnly: true, layouts: 5, externalNetwork: false }, null, 2));
  console.log('MICA_BOOKMARK_BAR_UI_OK bookmarks=' + fixture.length + ' folders=paginated nativePage=nonblank staleMenu=rejected newTab=ok layouts=5 visibility=ok');
}

(async () => {
  let app;
  try {
    app = await _electron.launch({ ...(executable ? { executablePath: path.resolve(executable) } : {}),
      args: [...(executable ? [] : [root]), '--user-data-dir=' + profile,
        '--disable-features=CalculateNativeWinOcclusion', '--disable-backgrounding-occluded-windows',
        '--disable-renderer-backgrounding', '--disable-background-timer-throttling'], env });
    await check(app);
  } finally {
    if (app) await app.close();
    // Only remove the exact, newly-created temporary fixture profile.
    assert.equal(path.dirname(profile), os.tmpdir());
    assert.ok(path.basename(profile).startsWith('mica-bookmarks-ui-'));
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  }
})().catch(error => { console.error(error.stack || error.message); process.exitCode = 1; });
