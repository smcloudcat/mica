// Offline task acceptance. Only opted-in private Win32 desktops and disposable profiles.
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
const output = path.resolve(arg('--out') || '.workbuddy/translation-tasks-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; daily-desktop GUI testing is refused.');
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const origin = 'https://translation.mica.example.org';

async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Refuse to overwrite successful evidence');
  fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-translation-tasks-'));
  const images = {}; let app;
  const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
    args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
  const close = async () => { const owned = app; app = null; await owned.close(); };
  const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(
    ([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const ready = async () => {
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
    const page = await app.firstWindow(); page.setDefaultTimeout(12000);
    await page.getByTestId('start-page').waitFor({ timeout: 25000 });
    await app.evaluate(({ app, BrowserWindow, Menu, session }) => {
      const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320, 480); win.setSize(1230, 930);
      const popup = Menu.prototype.popup;
      Menu.prototype.popup = function(options) {
        if (!globalThis.micaTaskMenu) return popup.call(this, options);
        const item = this.getMenuItemById(globalThis.micaTaskMenu); globalThis.micaTaskMenu = '';
        if (!item) throw new Error('Missing fixture menu command');
        item.click(); options.callback?.();
      };
      globalThis.micaTask = { mode: 200, requests: 0, released: null, delayed: null, malformedApply: false, badRestore: false, statusFailure: false };
      session.fromPartition('persist:mica-browser-v1').protocol.handle('https', async request => {
        const host = new URL(request.url).hostname, state = globalThis.micaTask;
        if (host === 'translation.mica.example.org') return new Response('<!doctype html><meta charset=utf-8><title>Translation task fixture</title>' +
          '<style>body{font-family:system-ui;margin:32px;color:#20332c;background:white;line-height:1.8}</style>' +
          '<p id=first>First task segment.</p><p id=second>Second task segment.</p><p>Third task segment.</p>',
        { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
        if (host !== 'translate.googleapis.com') return new Response('', { status: 403 });
        const body = new URLSearchParams(await request.text()), source = body.get('q');
        if (request.method !== 'POST' || !['First task segment.', 'Second task segment.', 'Third task segment.'].includes(source) ||
            request.headers.has('cookie') || request.headers.has('referer') || request.headers.has('authorization')) throw new Error('Invalid fixture request');
        state.requests++; const mode = state.mode;
        if (mode === 202 || mode === 206 && source !== 'First task segment.') await state.delayed;
        const status = [401, 403, 429, 503].includes(mode) ? mode : mode === 206 && source !== 'First task segment.' ? 503 : 200;
        return new Response(status !== 200 ? 'SECRET provider response body' : mode === 400 ? '{}' : JSON.stringify([[['Fixture translation: ' + source]]]),
          { status, headers: { 'Content-Type': 'application/json' } });
      });
      const load = process.getBuiltinModule('node:module').createRequire(app.getAppPath() + '/package.json');
      const { Translations } = load('./desktop/translation.cjs'), { NativeActionError } = load('./shared/action-errors.cjs');
      const run = Translations.prototype.run, status = Translations.prototype.status;
      Translations.prototype.run = async function(wc, command) {
        const state = globalThis.micaTask;
        if (state.badRestore && command.operation === 'restore') return false;
        const value = await run.call(this, wc, command);
        return state.malformedApply && command.operation === 'apply' ? null : value;
      };
      Translations.prototype.status = function(...args) {
        if (globalThis.micaTask.statusFailure) throw new NativeActionError('BRIDGE_UNAVAILABLE', 'SECRET native path');
        return status.apply(this, args);
      };
    });
    return page;
  };
  const setMode = mode => app.evaluate((_, mode) => {
    const state = globalThis.micaTask; state.mode = mode;
    if ([202, 206].includes(mode)) state.delayed = new Promise(resolve => { state.released = resolve; });
  }, mode);
  const count = () => app.evaluate(() => globalThis.micaTask.requests);
  const inspect = code => app.evaluate(({ webContents }, code) => {
    const page = webContents.getAllWebContents().find(wc => wc.getURL().startsWith('https://translation.mica.example.org/'));
    return page.executeJavaScript(code);
  }, code);
  const until = async (check, message) => {
    const end = Date.now() + 15000;
    while (Date.now() < end) { if (await check()) return; await new Promise(resolve => setTimeout(resolve, 80)); }
    throw new Error(message);
  };
  const open = async page => {
    await app.evaluate(() => { globalThis.micaTaskMenu = 'tools'; }); await page.getByTestId('more-menu-button').click();
    const fallback = page.getByTestId('open-page-tools');
    if (await fallback.isVisible()) { await app.evaluate(() => { globalThis.micaTaskMenu = ''; }); await fallback.click(); }
    await page.getByTestId('open-translate').click(); await page.getByTestId('translation-panel').waitFor();
  };
  const start = page => page.getByTestId('confirm-translate').click();
  const restore = async page => {
    await page.getByTestId('restore-translate').click();
    await page.getByTestId('translation-status').filter({ hasText: '尚未翻译' }).waitFor();
    assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 0);
  };
  const taskError = async (page, code) => {
    await page.getByTestId('translation-task-error').locator('code').filter({ hasText: code }).waitFor();
    assert.doesNotMatch(await page.getByTestId('translation-panel').innerText(), /SECRET|provider response body|Error invoking|\[object Object\]/);
    assert.doesNotMatch(await page.getByTestId('translation-status').innerText(), /翻译完成/);
  };
  const capture = async (page, label, id = 'translation-status') => {
    const win = await app.browserWindow(page);
    for (const [width, height] of [[1230, 930], [390, 844]]) {
      await win.evaluate((win, size) => win.setSize(...size), [width, height]);
      await page.getByTestId(id).scrollIntoViewIfNeeded(); await page.waitForTimeout(180);
      assert.ok(await page.getByTestId('panel-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'Horizontal overflow');
      const pixels = await app.evaluate(async ({ BrowserWindow }) => {
        const image = await BrowserWindow.getAllWindows()[0].webContents.capturePage(), bitmap = image.getBitmap();
        let min = 255, max = 0;
        for (let i = 0; i < bitmap.length; i += 16) { min = Math.min(min, bitmap[i]); max = Math.max(max, bitmap[i]); }
        return { size: image.getSize(), range: max - min };
      });
      assert.ok(pixels.size.width >= 380 && pixels.size.height > 400 && pixels.range > 60, 'Blank capture');
      const name = `${label}-${width}.png`, file = path.join(output, name);
      await page.screenshot({ path: file }); images[name] = digest(file);
    }
    await win.evaluate(win => win.setSize(1230, 930));
  };
  try {
    app = await launch(); let page = await ready();
    const initial = await invoke('snapshot'), expected = JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8'));
    assert.deepEqual(initial.build, expected);
    await invoke('settings', { restoreSession: false });
    await invoke('navigate', { input: origin + '/article' });
    await until(() => inspect("document.readyState==='complete' && !!document.querySelector('#first')"), 'Fixture page not ready');
    await open(page); assert.equal(await count(), 0); await page.getByTestId('translation-consent').check();
    for (const [mode, code] of [[401, 'PERMISSION_DENIED'], [403, 'PERMISSION_DENIED'], [429, 'CAPACITY_EXCEEDED'], [400, 'INVALID_INPUT']]) {
      await setMode(mode); await start(page); await taskError(page, code);
      const before = await count(); await invoke('translationSettings', { operation: 'get' }); await page.waitForTimeout(350);
      assert.equal(await count(), before); assert.equal(await page.getByTestId('translation-task-error').count(), 1);
      if (mode === 429) await capture(page, 'translation-quota', 'translation-task-error');
      await restore(page);
    }
    await setMode(206); await start(page);
    await page.getByTestId('translation-status').filter({ hasText: '已应用 1 段' }).waitFor();
    await app.evaluate(() => globalThis.micaTask.released()); await taskError(page, 'NETWORK_FAILED');
    assert.match(await page.getByTestId('translation-status').innerText(), /1 \/ 3/);
    await capture(page, 'translation-partial', 'translation-task-error');
    await restore(page); await setMode(200); await start(page);
    await page.getByTestId('translation-status').filter({ hasText: '翻译完成' }).waitFor();
    assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 3);
    await app.evaluate(() => { globalThis.micaTask.statusFailure = true; });
    await page.getByTestId('translation-status-warning').waitFor();
    assert.match(await page.getByTestId('translation-status').innerText(), /3 \/ 3/);
    assert.equal(await page.getByTestId('translation-status-error').locator('code').innerText(), 'BRIDGE_UNAVAILABLE');
    await capture(page, 'translation-progress-retained', 'translation-status-warning');
    await app.evaluate(() => { globalThis.micaTask.statusFailure = false; });
    await page.getByTestId('translation-status-refresh').click();
    await page.getByTestId('translation-status-warning').waitFor({ state: 'hidden' });
    await app.evaluate(() => { globalThis.micaTask.badRestore = true; });
    await page.getByTestId('restore-translate').click();
    await page.getByTestId('translation-operation-error').locator('code').filter({ hasText: 'INVALID_INPUT' }).waitFor();
    assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 3);
    await invoke('translationSettings', { operation: 'get' });
    assert.equal(await page.getByTestId('translation-operation-error').count(), 1);
    await app.evaluate(() => { globalThis.micaTask.badRestore = false; }); await restore(page);
    await setMode(202); const beforeStop = await count(); await start(page);
    await until(async () => await count() === beforeStop + 2, 'Two concurrent requests not started');
    await page.getByTestId('cancel-translate').click(); await app.evaluate(() => globalThis.micaTask.released());
    await page.getByTestId('translation-status').filter({ hasText: '已停止翻译' }).waitFor(); await page.waitForTimeout(500);
    assert.equal(await count(), beforeStop + 2); assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 0);
    await restore(page); await setMode(200);
    await app.evaluate(() => { globalThis.micaTask.malformedApply = true; }); await start(page); await taskError(page, 'INVALID_INPUT');
    await app.evaluate(() => { globalThis.micaTask.malformedApply = false; }); await restore(page);
    await start(page); await page.getByTestId('translation-status').filter({ hasText: '翻译完成' }).waitFor();
    await capture(page, 'translation-retried'); await restore(page);
    await page.getByLabel('翻译目标语言').selectOption('en'); await page.getByTestId('translation-preferences-save').click();
    await page.getByTestId('translation-settings-message').filter({ hasText: '偏好已保存' }).waitFor();
    const preferences = await invoke('translationSettings', { operation: 'get' });
    await invoke('bookmark', { url: origin + '/saved', title: 'Translation cold-start fixture' });
    const saved = await invoke('snapshot'); await close();
    for (let round = 1; round <= 2; round++) {
      app = await launch(); page = await ready();
      assert.deepEqual(await invoke('translationSettings', { operation: 'get' }), preferences);
      assert.deepEqual((await invoke('snapshot')).bookmarks, saved.bookmarks);
      assert.equal(await count(), 0, 'Cold restart replayed translation');
      if (round === 1) await close();
    }
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ at: new Date().toISOString(), version: initial.version,
      buildId: initial.build.id, sourceSha256: initial.build.sourceSha256, executable: executablePath || null,
      asarSha256: executablePath ? digest(path.join(path.dirname(executablePath), 'resources/app.asar')) : null,
      buildIdentity: true, taskErrorCodes: true, authAndQuota: true, partialProgress: true, explicitRetry: true,
      statusFailureRetainsProgress: true, unrelatedSuccessPreservesError: true, lateCancellation: true,
      invalidApplyRejected: true, failedRestoreRetry: true, translationPreferences: true,
      repeatedColdStart: true, coldStartRounds: 2, nonblankPanel: true, images,
      externalNetwork: false, globalInput: false, dailyProfileUsed: false, realProviderUsed: false }, null, 2), { flag: 'wx' });
    console.log('MICA_TRANSLATION_TASKS_OK codes=stable partial=retained cancel=late-safe retry=explicit coldStarts=2');
  } finally {
    if (app) { await app.evaluate(() => globalThis.micaTask?.released?.()).catch(() => {}); await close(); }
    const owned = fs.realpathSync(profile);
    assert.equal(path.dirname(owned), temp); assert.ok(path.basename(owned).startsWith('mica-translation-tasks-'));
    fs.rmSync(owned, { recursive: true, force: true });
  }
}
main().catch(error => { console.error('MICA_TRANSLATION_TASKS_FAILED', error.message); process.exitCode = 1; });
