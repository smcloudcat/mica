// Synthetic, offline receipt acceptance. Never launch on the daily desktop/profile.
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
const output = path.resolve(arg('--out') || '.workbuddy/backup-receipts-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; daily-desktop GUI testing is refused.');
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;

async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Refuse to overwrite successful evidence');
  fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-backup-receipts-'));
  const format = require('../shared/backup.cjs');
  const source = '// ==UserScript==\n// @name Receipt fixture\n// @match https://receipt.example.org/*\n// @grant none\n// ==/UserScript==\n';
  const script = (i, source) => ({ id: `11111111-1111-4111-8111-${String(i).padStart(12, '0')}`, source, enabled: false });
  const mark = i => ({ title: `Receipt ${i}`, url: `https://receipt.example.org/${i}`, time: 1798704000000 });
  const passphrase = 'synthetic-receipt-passphrase';
  const data = { bookmarks: [mark(1)], scripts: [script(1, source), script(2, 'not a user script')],
    credentials: [{ id: 'receipt-credential-1', label: 'Receipt', url: 'https://receipt.example.org/',
      username: 'fixture', password: 'synthetic-password', updated: 1798704000000 }] };
  const partialFile = path.join(profile, 'synthetic-partial.json');
  const correctedFile = path.join(profile, 'synthetic-corrected.json');
  const transactionFile = path.join(profile, 'synthetic-transaction.json');
  const rollbackFile = path.join(profile, 'synthetic-rollback.json');
  fs.writeFileSync(partialFile, format.encryptBackup(format.buildBackup(data, { encrypted: true }), passphrase));
  fs.writeFileSync(correctedFile, format.encryptBackup(format.buildBackup({ ...data,
    scripts: [script(1, source), script(2, source)] }, { encrypted: true }), passphrase));
  fs.writeFileSync(transactionFile, JSON.stringify(format.buildBackup({ bookmarks: [mark(2)], history: [{ ...mark(2), visits: 1 }] })));
  let app;
  const images = {};
  const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
    args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
  const close = async () => { const owned = app; app = null; await owned.close(); };
  const ready = async () => {
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
    const page = await app.firstWindow(); page.setDefaultTimeout(12000);
    await page.getByTestId('start-page').waitFor({ timeout: 25000 });
    await app.evaluate(({ app, BrowserWindow, Menu, dialog, session }) => {
      const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320, 480); win.setSize(1230, 930);
      const popup = Menu.prototype.popup;
      Menu.prototype.popup = function(options) {
        if (globalThis.micaReceiptMenu !== 'settings') return popup.call(this, options);
        globalThis.micaReceiptMenu = '';
        const item = this.getMenuItemById('settings'); if (!item) throw new Error('Missing settings command');
        item.click(); options.callback?.();
      };
      dialog.showOpenDialog = async () => ({ canceled: false, filePaths: [globalThis.micaReceiptPick] });
      dialog.showSaveDialog = async () => ({ canceled: true });
      session.fromPartition('persist:mica-browser-v1').protocol.handle('https', () => new Response('', { status: 403 }));
      const load = process.getBuiltinModule('node:module').createRequire(app.getAppPath() + '/package.json');
      const { VaultStore } = load('./desktop/vault.cjs'), { NativeActionError } = load('./shared/action-errors.cjs');
      const encode = VaultStore.prototype.encode;
      VaultStore.prototype.encode = function(...args) {
        if (globalThis.micaReceiptFailVault) {
          globalThis.micaReceiptFailVault = false;
          throw new NativeActionError('SAVE_FAILED', 'SECRET PRIVATE_PATH https://private.invalid');
        }
        return encode.apply(this, args);
      };
      const io = load('node:fs').promises, path = load('node:path');
      const rename = io.rename;
      io.rename = async function(from, to) {
        if (globalThis.micaReceiptDisk && to === path.join(app.getPath('userData'), 'history.json') && from.endsWith('.txn'))
          throw Object.assign(new Error('SECRET PRIVATE_PATH'), { code: 'ENOSPC' });
        if (globalThis.micaReceiptRollback && to === path.join(app.getPath('userData'), 'browser.json') && from.endsWith('.restore'))
          throw Object.assign(new Error('SECRET PRIVATE_PATH'), { code: 'EACCES' });
        return rename.call(this, from, to);
      };
    });
    return page;
  };
  const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(
    ([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const open = async page => {
    await app.evaluate(() => { globalThis.micaReceiptMenu = 'settings'; });
    await page.getByTestId('more-menu-button').click();
    if (await page.getByTestId('more-settings').isVisible()) {
      await app.evaluate(() => { globalThis.micaReceiptMenu = ''; });
      await page.getByTestId('more-settings').click();
    }
    await page.getByTestId('settings-group-migration').click();
    await page.getByTestId('backup-settings').waitFor();
  };
  const pick = async (page, file, retry = false, encrypted = false) => {
    await app.evaluate((_, file) => { globalThis.micaReceiptPick = file; }, file);
    await page.getByTestId(retry ? 'backup-retry' : 'backup-import-pick').click();
    if (encrypted) {
      await page.getByTestId('restore-passphrase').fill(passphrase);
      await page.getByTestId('backup-preview').click();
    }
    await page.getByTestId('backup-preview-result').waitFor();
  };
  const applied = async (page, title) => {
    await page.getByTestId('backup-apply').click();
    await page.getByTestId('backup-receipt-title').filter({ hasText: title }).waitFor();
    assert.equal(await page.getByTestId('backup-receipt-title').innerText(), title);
    assert.doesNotMatch(await page.getByTestId('backup-restore').innerText(), /SECRET|PRIVATE_PATH|private\.invalid|Error invoking|\[object Object\]/);
  };
  const capture = async (page, label) => {
    const win = await app.browserWindow(page);
    for (const [width, height] of [[1230, 930], [632, 720]]) {
      await win.evaluate((win, size) => win.setSize(...size), [width, height]);
      await page.getByTestId('backup-receipt').scrollIntoViewIfNeeded(); await page.waitForTimeout(180);
      assert.ok(await page.getByTestId('panel-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'Horizontal overflow');
      const pixels = await app.evaluate(async ({ BrowserWindow }) => {
        const image = await BrowserWindow.getAllWindows()[0].webContents.capturePage(), bitmap = image.getBitmap();
        let min = 255, max = 0;
        for (let i = 0; i < bitmap.length; i += 16) { min = Math.min(min, bitmap[i]); max = Math.max(max, bitmap[i]); }
        return { size: image.getSize(), range: max - min };
      });
      assert.ok(pixels.size.width > 500 && pixels.size.height > 400 && pixels.range > 60, 'Blank capture');
      const name = `${label}-${width}.png`, file = path.join(output, name);
      await page.screenshot({ path: file }); images[name] = digest(file);
    }
    await win.evaluate(win => win.setSize(1230, 930));
  };
  try {
    app = await launch(); let page = await ready();
    const initial = await invoke('snapshot');
    const expected = JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8'));
    assert.deepEqual(initial.build, expected);
    await open(page); await pick(page, partialFile, false, true);
    await app.evaluate(() => { globalThis.micaReceiptFailVault = true; });
    await applied(page, '导入部分完成');
    assert.match(await page.getByTestId('backup-receipt-bookmarks').innerText(), /新增 1/);
    assert.match(await page.getByTestId('backup-receipt-scripts').innerText(), /新增 1.*未写入 1.*INVALID_INPUT/s);
    assert.match(await page.getByTestId('backup-receipt-credentials').innerText(), /新增 0.*未写入 1.*SAVE_FAILED/s);
    const partial = await invoke('snapshot');
    assert.equal(partial.bookmarks.length, 1); assert.equal(partial.scripts.length, 1); assert.equal(partial.credentials.length, 0);
    await page.getByTestId('backup-export-plain').click();
    assert.equal(await page.getByTestId('backup-receipt-title').innerText(), '导入部分完成');
    await capture(page, 'backup-partial');
    await pick(page, correctedFile, true, true);
    assert.equal((await invoke('snapshot')).credentials.length, 0, 'File reselection applied without confirmation');
    await applied(page, '导入完成');
    assert.match(await page.getByTestId('backup-receipt-bookmarks').innerText(), /新增 0.*重复 1/);
    const accepted = await invoke('snapshot');
    assert.equal(accepted.bookmarks.length, 1); assert.equal(accepted.scripts.length, 2); assert.equal(accepted.credentials.length, 1);
    await capture(page, 'backup-retried'); await page.getByTestId('backup-done').click();
    await pick(page, correctedFile, false, true); await applied(page, '导入完成');
    assert.match(await page.getByTestId('backup-receipt-credentials').innerText(), /新增 0.*重复 1/);
    assert.match(await page.getByTestId('backup-receipt-scripts').innerText(), /新增 0.*重复 2/);
    await page.getByTestId('backup-done').click();
    await pick(page, transactionFile);
    await app.evaluate(() => { globalThis.micaReceiptDisk = true; });
    await applied(page, '导入未完成');
    assert.equal((await invoke('snapshot')).bookmarks.length, 1);
    assert.deepEqual(await page.getByTestId('backup-receipt-code').allTextContents(), ['DISK_FULL', 'DISK_FULL']);
    await capture(page, 'backup-disk-full');
    await app.evaluate(() => { globalThis.micaReceiptDisk = false; });
    await pick(page, transactionFile, true); await applied(page, '导入完成');
    const committed = await invoke('snapshot'); assert.equal(committed.bookmarks.length, 2); assert.equal(committed.history.length, 1);
    await close();
    for (let round = 1; round <= 2; round++) {
      app = await launch(); page = await ready();
      const cold = await invoke('snapshot');
      for (const key of ['bookmarks', 'history', 'scripts', 'credentials']) assert.deepEqual(cold[key], committed[key], `Cold start ${round}: ${key}`);
      if (round === 1) await close();
    }
    const before = await invoke('snapshot');
    const homeBefore = await page.evaluate(() => localStorage.getItem('mica.start.v1'));
    fs.writeFileSync(rollbackFile, JSON.stringify(format.buildBackup({ bookmarks: [mark(3)], history: [{ ...mark(3), visits: 1 }],
      settings: { theme: before.settings.theme === 'dark' ? 'light' : 'dark' },
      startSettings: { layout: 'compact', wallpaper: { kind: 'tide' }, links: [] } })));
    await open(page); await pick(page, rollbackFile);
    await page.getByTestId('restore-category-settings').check(); await page.getByTestId('restore-category-startSettings').check();
    await app.evaluate(() => { globalThis.micaReceiptDisk = true; globalThis.micaReceiptRollback = true; });
    await applied(page, '导入结果待核对');
    assert.equal(await page.getByTestId('backup-retry').count(), 0);
    assert.match(await page.getByTestId('backup-error').innerText(), /暂勿重复导入/);
    const after = await invoke('snapshot'); assert.equal(after.settings.theme, before.settings.theme);
    assert.equal(await page.evaluate(() => localStorage.getItem('mica.start.v1')), homeBefore);
    assert.equal(JSON.parse(fs.readFileSync(path.join(profile, 'browser.json'), 'utf8')).bookmarks.length, 3,
      'Expected a real incomplete rollback in the disposable profile');
    assert.equal(JSON.parse(fs.readFileSync(path.join(profile, 'history.json'), 'utf8')).length, 1);
    await capture(page, 'backup-rollback-review');
    const asar = executablePath ? digest(path.join(path.dirname(executablePath), 'resources/app.asar')) : null;
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ at: new Date().toISOString(), version: before.version,
      buildId: before.build.id, sourceSha256: before.build.sourceSha256, executable: executablePath || null, asarSha256: asar,
      buildIdentity: true, perCategoryErrors: true, partialWriteRetry: true, scriptSkipAccounting: true,
      explicitConfirmation: true, duplicatesOnly: true, unrelatedExportPreservesReceipt: true, diskFailureRetry: true,
      incompleteRollback: true, followupWritesStopped: true, repeatedColdStart: true, coldStartRounds: 2,
      nonblankPanel: true, images, externalNetwork: false, globalInput: false, dailyProfileUsed: false,
      nativePickerUsed: false, realDiskFull: false }, null, 2), { flag: 'wx' });
    console.log('MICA_BACKUP_RECEIPTS_OK partial=verified retry=explicit coldStarts=2 rollback=review-required');
  } finally {
    if (app) await close();
    const owned = fs.realpathSync(profile);
    assert.equal(path.dirname(owned), temp); assert.ok(path.basename(owned).startsWith('mica-backup-receipts-'));
    fs.rmSync(owned, { recursive: true, force: true });
  }
}
main().catch(error => { console.error(error.message); process.exitCode = 1; });
