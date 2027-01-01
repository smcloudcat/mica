// Offline acceptance on a private Win32 desktop, using an owned disposable profile.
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
const output = path.resolve(arg('--out') || '.workbuddy/credential-actions-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; daily-desktop GUI testing is refused.');
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const header = 'name,url,username,password,note\r\n';
const csv = header + 'Original,https://example.com/,original,fixture-original,\r\n' +
  'Conflict,https://example.com/login,original,fixture-conflicting,\r\n' +
  'Imported,https://other.example.com/,imported,fixture-imported,\r\n' +
  'Invalid,https://invalid.example.com/,invalid,,\r\n';
async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Keep earlier acceptance unchanged');
  fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-credential-actions-'));
  const file = path.join(profile, 'fixture.csv'), vault = path.join(profile, 'passwords.enc'), images = {};
  let app;
  const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
    args: [...(executablePath ? [] : [root]), '--user-data-dir=' + profile, '--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
  const close = async () => { const owned = app; app = null; await owned.close(); };
  const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(
    ([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const ready = async () => {
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
    const page = await app.firstWindow(); page.setDefaultTimeout(12000); await page.getByTestId('start-page').waitFor({ timeout: 25000 });
    await app.evaluate(({ app, BrowserWindow, dialog }, file) => {
      const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320, 480); win.setSize(1230, 930);
      const load = process.getBuiltinModule('node:module').createRequire(app.getAppPath() + '/package.json');
      const { CredentialCsvImport } = load('./desktop/credential-csv.cjs'), { VaultStore } = load('./desktop/vault.cjs');
      const { NativeActionError } = load('./shared/action-errors.cjs');
      globalThis.micaCredentialFixture = { file, cancel: false, response: 1, mode: '', imports: 0, writes: 0, prompts: [] };
      dialog.showOpenDialog = async () => ({ canceled: globalThis.micaCredentialFixture.cancel, filePaths: [file] });
      dialog.showMessageBox = async (_win, options) => {
        const state = globalThis.micaCredentialFixture; state.prompts.push(options); return { response: state.response };
      };
      const run = CredentialCsvImport.prototype.run, save = VaultStore.prototype.save;
      CredentialCsvImport.prototype.run = async function(...args) {
        const state = globalThis.micaCredentialFixture; state.imports++;
        if (state.mode === 'delay') return new Promise((resolve, reject) => { state.release = () => reject(new NativeActionError('TIMEOUT', 'PRIVATE native details')); });
        if (state.mode === 'malformed') return { total: 9, added: 1, duplicate: 0, conflict: 0, invalid: 0, capacity: 0, password: 'PRIVATE' };
        return run.apply(this, args);
      };
      VaultStore.prototype.save = function(...args) {
        const state = globalThis.micaCredentialFixture; state.writes++;
        if (state.mode === 'locked') throw new NativeActionError('VAULT_LOCKED', 'PRIVATE encryption details');
        if (['ENOSPC', 'EPERM'].includes(state.mode)) throw Object.assign(new Error('PRIVATE file path'), { code: state.mode });
        return save.apply(this, args);
      };
    }, file);
    return page;
  };
  const mode = value => app.evaluate((_, value) => { globalThis.micaCredentialFixture.mode = value; }, value);
  const error = async (page, scope, code) => {
    await page.getByTestId(`credential-${scope}-error-code`).filter({ hasText: code }).waitFor();
    assert.doesNotMatch(await page.getByTestId('credentials-panel').innerText(), /PRIVATE|Error invoking|fixture-(?:original|imported|conflicting)|\[object Object\]/);
    assert.equal(await page.getByTestId('action-error-code').count(), 0, 'Scoped failure leaked into global banner');
  };
  const capture = async (page, label, id) => {
    const win = await app.browserWindow(page);
    for (const [width, height] of [[1230, 930], [390, 844]]) {
      await win.evaluate((win, size) => win.setSize(...size), [width, height]);
      await page.getByTestId(id).scrollIntoViewIfNeeded(); await page.waitForTimeout(180);
      assert.ok(await page.getByTestId('panel-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'Horizontal overflow');
      assert.ok(await page.getByTestId('credentials-panel').evaluate(panel => [...panel.querySelectorAll('.credential-action-error')].every(notice => {
        const body = notice.querySelector('.ui-notice-body').getBoundingClientRect(), box = notice.getBoundingClientRect();
        const actions = notice.querySelector('.ui-notice-actions').getBoundingClientRect();
        return body.width >= Math.min(180, box.width - 64) && actions.top >= body.bottom - 1;
      })), 'Error actions compressed or overlapped the reason');
      const range = await app.evaluate(async ({ BrowserWindow }) => {
        const bitmap = (await BrowserWindow.getAllWindows()[0].webContents.capturePage()).getBitmap(); let min = 255, max = 0;
        for (let i = 0; i < bitmap.length; i += 16) { min = Math.min(min, bitmap[i]); max = Math.max(max, bitmap[i]); } return max - min;
      });
      assert.ok(range > 60, 'Blank panel'); const name = `${label}-${width}.png`, image = path.join(output, name);
      await page.screenshot({ path: image }); images[name] = digest(image);
    }
    await win.evaluate(win => win.setSize(1230, 930));
  };
  try {
    app = await launch(); let page = await ready();
    const initial = await invoke('snapshot'), expected = JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8'));
    assert.deepEqual(initial.build, expected); await invoke('settings', { restoreSession: false });
    await invoke('saveCredential', { revision: 0, credential: { label: 'Original', url: 'https://example.com/', username: 'original', password: 'fixture-original', note: '' } });
    await page.getByTestId('open-credentials').click(); const before = fs.readFileSync(vault);
    const picker = page.getByTestId('credential-import');
    fs.writeFileSync(file, 'wrong,header\nPRIVATE,fixture-secret\n'); await picker.click(); await error(page, 'import', 'INVALID_INPUT');
    assert.deepEqual(fs.readFileSync(vault), before); await capture(page, 'credential-invalid', 'credential-import-error');
    await invoke('settings', { theme: 'light' }); assert.equal(await page.getByTestId('credential-import-error').count(), 1);
    await app.evaluate(() => { globalThis.micaCredentialFixture.cancel = true; });
    await page.getByTestId('credential-import-retry').click(); await page.waitForFunction(() => !document.querySelector('[data-testid=credential-import]').disabled);
    assert.equal(await page.getByTestId('credential-import-receipt').count(), 0); assert.deepEqual(fs.readFileSync(vault), before);
    await app.evaluate(() => { globalThis.micaCredentialFixture.cancel = false; });
    fs.writeFileSync(file, Buffer.alloc(2 * 1024 * 1024 + 1)); await picker.click(); await error(page, 'import', 'CAPACITY_EXCEEDED');
    fs.writeFileSync(file, csv);
    for (const [fault, code] of [['locked', 'VAULT_LOCKED'], ['EPERM', 'PERMISSION_DENIED'], ['ENOSPC', 'DISK_FULL']]) {
      await mode(fault); await picker.click(); await error(page, 'import', code);
      assert.deepEqual(fs.readFileSync(vault), before); assert.equal((await invoke('snapshot')).credentials.length, 1);
    }
    await capture(page, 'credential-save-failed', 'credential-import-error');
    await mode(''); await page.getByTestId('credential-import-retry').click();
    await page.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 1 条' }).waitFor();
    assert.match(await page.getByTestId('credential-import-receipt').innerText(), /重复 1 条、冲突 1 条、无效 1 条/);
    assert.equal(await page.getByTestId('credential-import-receipt').getAttribute('data-partial'), 'true');
    const imported = await invoke('snapshot'); assert.equal(imported.credentials.length, 2);
    const original = imported.credentials.find(row => row.username === 'original'), added = imported.credentials.find(row => row.username === 'imported');
    const encrypted = fs.readFileSync(vault); assert.ok(!encrypted.toString().includes('fixture-original'));
    assert.equal(await app.evaluate(({ safeStorage }, encoded) => {
      const rows = JSON.parse(safeStorage.decryptString(Buffer.from(encoded, 'base64')));
      return rows.find(row => row.username === 'original').password === 'fixture-original' && rows.find(row => row.username === 'imported').password === 'fixture-imported';
    }, encrypted.toString()), true);
    await capture(page, 'credential-imported', 'credential-import-receipt');
    await picker.click(); await page.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 0 条（没有新增记录）' }).waitFor();
    assert.deepEqual(fs.readFileSync(vault), encrypted, 'Duplicate-only import rewrote the vault');
    await mode('malformed'); await picker.click(); await error(page, 'import', 'BRIDGE_UNAVAILABLE');
    assert.equal(await page.getByTestId('credential-import-receipt').count(), 0);
    await mode('ENOSPC');
    await page.locator('.collection-item').filter({ hasText: 'Imported' }).getByLabel('删除密码记录', { exact: true }).click();
    await page.getByTestId('credential-confirm-remove').click(); await error(page, 'remove', 'DISK_FULL');
    assert.deepEqual(fs.readFileSync(vault), encrypted);
    assert.equal(await page.getByTestId('credential-import-error').count(), 1, 'Delete error cleared import error');
    await capture(page, 'credential-remove-failed', 'credential-remove-error'); await mode('');
    await invoke('saveCredential', { revision: imported.credentialRevision, credential: { ...original, note: 'Changed after delete confirmation', password: '' } });
    const countBeforeStale = await app.evaluate(() => globalThis.micaCredentialFixture.writes);
    await page.getByTestId('credential-confirm-remove').click(); await error(page, 'remove', 'STALE_DOCUMENT');
    assert.equal(await app.evaluate(() => globalThis.micaCredentialFixture.writes), countBeforeStale);
    await page.getByTestId('credential-remove-retry').click();
    assert.equal((await invoke('snapshot')).credentials.length, 2, 'Retry deleted without fresh confirmation');
    await page.getByTestId('credential-confirm-remove').click(); await page.getByTestId('credential-message').filter({ hasText: '已删除' }).waitFor();
    assert.deepEqual((await invoke('snapshot')).credentials.map(row => row.id), [original.id]);
    assert.equal(await page.getByTestId('credential-import-error').count(), 1, 'Successful delete cleared import failure');
    await mode('delay'); const calls = await app.evaluate(() => globalThis.micaCredentialFixture.imports);
    await picker.evaluate(button => { button.click(); button.click(); });
    await page.getByTestId('credential-pending').waitFor();
    assert.equal(await app.evaluate(() => globalThis.micaCredentialFixture.imports), calls + 1);
    await page.getByTitle('我的收藏', { exact: true }).click(); await page.getByTestId('open-credentials').click();
    await app.evaluate(() => globalThis.micaCredentialFixture.release()); await page.waitForTimeout(250);
    assert.equal(await page.getByTestId('credential-import-error').count(), 0, 'Late failure affected reopened panel');
    await mode(''); const saved = await invoke('snapshot');
    await close();
    for (let round = 1; round <= 2; round++) {
      app = await launch(); page = await ready(); const state = await invoke('snapshot');
      assert.deepEqual(state.credentials, saved.credentials); assert.equal(state.credentialsLocked, false);
      assert.equal(await app.evaluate(() => globalThis.micaCredentialFixture.imports), 0, 'Cold start replayed import');
      assert.ok(!JSON.stringify(state).includes('fixture-original')); if (round === 1) await close();
    }
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ at: new Date().toISOString(), version: initial.version,
      buildId: initial.build.id, sourceSha256: initial.build.sourceSha256, executable: executablePath || null,
      asarSha256: executablePath ? digest(path.join(path.dirname(executablePath), 'resources/app.asar')) : null,
      buildIdentity: true, credentialErrorCodes: true, pickerCancellation: true, freshPickerRetry: true, receiptValidation: true,
      partialCounts: true, duplicateImportNoWrite: true, vaultFailurePreservesData: true, osEncryptionVerified: true,
      deleteReconfirmation: true, staleConfirmationRejected: true, unrelatedSuccessPreservesError: true, lateResultOwnership: true,
      duplicateClickGuard: true, repeatedColdStart: true, coldStartRounds: 2, nonblankPanel: true, images,
      nativeDialogSelection: 'fixture', externalNetwork: false, globalInput: false, dailyProfileUsed: false }, null, 2), { flag: 'wx' });
    console.log('MICA_CREDENTIAL_ACTIONS_OK errors=stable receipts=validated retry=fresh delete=reconfirmed encryption=OS coldStarts=2');
  } finally {
    if (app) { await app.evaluate(() => globalThis.micaCredentialFixture?.release?.()).catch(() => {}); await close(); }
    const owned = fs.realpathSync(profile); assert.equal(path.dirname(owned), temp); assert.ok(path.basename(owned).startsWith('mica-credential-actions-'));
    fs.rmSync(owned, { recursive: true, force: true });
  }
}
main().catch(error => { console.error('MICA_CREDENTIAL_ACTIONS_FAILED', error.message); process.exitCode = 1; });
