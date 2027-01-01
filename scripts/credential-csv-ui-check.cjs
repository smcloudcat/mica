const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const executable = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = path.resolve(process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6) || '.workbuddy/credential-csv-proof');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Run through scripts/run-isolated-desktop.ps1; no test was started on the daily desktop.');
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-csv-ui-'));
const csvFile = path.join(profile, 'fixture.csv');
const secret = ' fixture,pw"exact ';
const existing = 'fixture-original-only';
const csv = 'name,url,username,password,note\r\n' +
  'Existing,https://example.com/login,existing,fixture-conflict,\r\n' +
  'Imported,https://example.com/,new-user," fixture,pw""exact ","first line\r\nsecond line"\r\n' +
  'Duplicate,https://example.com/path,new-user," fixture,pw""exact ",\r\n' +
  'Other,https://other.example.com/,other-user,fixture-other-secret,\r\n' +
  'Invalid,https://invalid.example.com/,user,,\r\n';
fs.writeFileSync(csvFile, csv);
fs.writeFileSync(path.join(profile, 'browser.json'), JSON.stringify({ settings: { theme: 'light', restoreSession: false } }));
fs.mkdirSync(output, { recursive: true });
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const launch = () => _electron.launch({ ...(executable ? { executablePath: path.resolve(executable) } : {}), env,
  args: [...(executable ? [] : [root]), '--user-data-dir=' + profile, '--disable-features=CalculateNativeWinOcclusion',
    '--disable-backgrounding-occluded-windows', '--disable-renderer-backgrounding', '--disable-background-timer-throttling'] });

async function check(app) {
  assert.equal(path.resolve(await app.evaluate(({ app }) => app.getPath('userData'))), profile);
  let chrome = await app.firstWindow(); chrome.setDefaultTimeout(10000);
  const invoke = (action, payload = {}) => chrome.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const snapshot = () => invoke('snapshot');
  await chrome.getByTestId('start-page').waitFor();
  await app.evaluate(({ BrowserWindow, dialog }, file) => {
    globalThis.csvFixture = { response: 0, cancel: false, prompts: [] };
    dialog.showOpenDialog = async () => ({ canceled: globalThis.csvFixture.cancel, filePaths: [file] });
    dialog.showMessageBox = async (_window, options) => {
      globalThis.csvFixture.prompts.push(options);
      return { response: globalThis.csvFixture.response };
    };
    const win = BrowserWindow.getAllWindows()[0]; win.webContents.setBackgroundThrottling(false);
    win.setMinimumSize(320,440); win.setBounds({ x: 0, y: 0, width: 1080, height: 820 });
  }, csvFile);
  await invoke('saveCredential', { revision: 0, credential: { label: 'Existing', url: 'https://example.com/',
    username: 'existing', password: existing, note: '' } });
  await chrome.getByTestId('open-credentials').click();
  const button = chrome.getByTestId('credential-import');
  await button.click(); await button.waitFor({ state: 'visible' });
  await chrome.waitForFunction(() => !document.querySelector('[data-testid="credential-import"]').disabled);
  assert.equal((await snapshot()).credentials.length, 1, 'Cancel changed the vault');
  const before = fs.readFileSync(path.join(profile, 'passwords.enc'));
  await app.evaluate(() => { globalThis.csvFixture.response = 1; });
  await button.click();
  await chrome.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 2 条' }).waitFor();
  let state = await snapshot();
  assert.equal(state.credentials.length, 3);
  assert.equal(state.credentialRevision, 2);
  assert.equal(state.credentials.find(row => row.username === 'new-user').note, 'first line\nsecond line');
  assert.ok(!JSON.stringify(state).includes(secret), 'Snapshot disclosed the imported password');
  assert.ok(!before.equals(fs.readFileSync(path.join(profile, 'passwords.enc'))));
  assert.ok(!fs.readFileSync(path.join(profile, 'passwords.enc'), 'utf8').includes(secret));
  const encrypted = await app.evaluate(({ safeStorage }, expected) => {
    const rows = JSON.parse(safeStorage.decryptString(Buffer.from(expected.encoded, 'base64')));
    return rows.length === 3 && rows.find(row => row.username === 'new-user').password === expected.secret &&
      rows.find(row => row.username === 'existing').password === expected.existing;
  }, { secret, existing, encoded: fs.readFileSync(path.join(profile, 'passwords.enc'), 'utf8') });
  assert.equal(encrypted, true, 'OS-encrypted vault did not preserve the exact imported secret or original record');
  const prompts = await app.evaluate(() => globalThis.csvFixture.prompts);
  assert.ok(!JSON.stringify(prompts).includes(secret) && !JSON.stringify(prompts).includes('new-user'));
  assert.ok(prompts[0].message.includes('重复 1 条') && prompts[0].message.includes('冲突 1 条') && prompts[0].message.includes('无效 1 条'));
  assert.equal(prompts[0].defaultId, 0);
  await button.click();
  await chrome.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 0 条' }).waitFor();
  assert.equal((await snapshot()).credentialRevision, 2, 'Repeated import rewrote the vault');
  await app.evaluate(() => { globalThis.csvFixture.cancel = true; });
  await button.click();
  await chrome.waitForFunction(() => !document.querySelector('[data-testid="credential-import"]').disabled);
  assert.equal((await snapshot()).credentialRevision, 2);

  const bulkRows = Array.from({ length: 553 }, (_, index) =>
    `Bulk ${index},https://bulk.example.com/,bulk-user-${index},fixture-bulk-${index},`);
  await app.evaluate(() => { globalThis.csvFixture.cancel = false; });
  fs.writeFileSync(csvFile, 'name,url,username,password,note\n' + bulkRows.slice(0, 500).join('\n'));
  await button.click();
  await chrome.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 500 条' }).waitFor();
  const originalBulk = (await snapshot()).credentials.filter(row => row.username.startsWith('bulk-user-'));
  assert.equal(originalBulk.length, 500);
  fs.writeFileSync(csvFile, 'name,url,username,password,note\n' + bulkRows.join('\n') + '\nInvalid,https://bulk.example.com/,invalid,,');
  await button.click();
  await chrome.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 53 条；跳过重复 500 条、冲突 0 条、无效 1 条、超出容量 0 条' }).waitFor();
  state = await snapshot();
  assert.equal(state.credentials.length, 556);
  assert.deepEqual(state.credentials.filter(row => originalBulk.some(original => original.id === row.id)), originalBulk);
  const recoveredExactly = await app.evaluate(({ safeStorage }, encoded) => {
    const rows = JSON.parse(safeStorage.decryptString(Buffer.from(encoded, 'base64')));
    return rows.length === 556 && rows.filter(row => row.username.startsWith('bulk-user-')).every(row =>
      row.password === 'fixture-bulk-' + row.username.slice('bulk-user-'.length));
  }, fs.readFileSync(path.join(profile, 'passwords.enc'), 'utf8'));
  assert.equal(recoveredExactly, true);
  const recoveredVault = fs.readFileSync(path.join(profile, 'passwords.enc'));
  await button.click();
  await chrome.getByTestId('credential-import-receipt').filter({ hasText: '已加密导入 0 条（没有新增记录）；跳过重复 553 条' }).waitFor();
  assert.deepEqual(fs.readFileSync(path.join(profile, 'passwords.enc')), recoveredVault);
  const rows = chrome.locator('[data-testid="credentials-panel"] .collection-item');
  await chrome.waitForFunction(() => document.querySelectorAll('[data-testid="credentials-panel"] .collection-item').length === 60);
  await chrome.getByTestId('credential-more').click();
  assert.equal(await rows.count(), 120);
  await chrome.getByTestId('credential-search').fill('bulk-user-552');
  await chrome.waitForFunction(() => document.querySelectorAll('[data-testid="credentials-panel"] .collection-item').length === 1);
  assert.ok((await rows.textContent()).includes('bulk-user-552'));
  await chrome.getByTestId('credential-search').fill('');
  await chrome.waitForFunction(() => document.querySelectorAll('[data-testid="credentials-panel"] .collection-item').length === 60);

  async function layout(width, height, name, android = false) {
    await app.evaluate(({ BrowserWindow }, bounds) => (globalThis.csvFixture.layoutWindowId
      ? BrowserWindow.fromId(globalThis.csvFixture.layoutWindowId) : BrowserWindow.getAllWindows()[0]).setBounds(bounds), { x: 0, y: 0, width, height });
    await chrome.waitForFunction(width => Math.abs(innerWidth - width) <= 1, width);
    await new Promise(resolve => setTimeout(resolve, 200));
    await chrome.screenshot({ path: path.join(output, name + '.png') });
    const geometry = await chrome.getByTestId('credentials-panel').evaluate(panel => {
      const actions = [...panel.querySelector('.library-actions').querySelectorAll('button')];
      const r = panel.getBoundingClientRect();
      return { width: innerWidth, scroll: document.documentElement.scrollWidth,
        clipped: actions.some(button => { const b = button.getBoundingClientRect(); return b.left < r.left || b.right > r.right + 1; }),
        height: Math.min(...actions.map(button => button.getBoundingClientRect().height)),
        overlap: actions.some((button, i) => actions.slice(0,i).some(previous => {
          const a = button.getBoundingClientRect(), b = previous.getBoundingClientRect();
          return a.left < b.right - 1 && a.right > b.left + 1 && a.top < b.bottom - 1 && a.bottom > b.top + 1;
        })) };
    });
    assert.ok(geometry.scroll <= geometry.width && !geometry.clipped && !geometry.overlap, 'CSV actions overflow or overlap');
    if (android) assert.ok(geometry.height >= 48, 'Android CSV action is too small');
  }
  await layout(1080,820,'windows-passwords');
  await layout(632,720,'windows-narrow');
  state = await snapshot(); state.platform = 'android';
  state.tabs = [{ id: 'layout-home', title: '新标签页', url: 'mica://newtab' }]; state.activeId = 'layout-home';
  const layoutFile = path.join(profile, 'layout-fixture.json'); fs.writeFileSync(layoutFile, JSON.stringify(state));
  const ready = app.waitForEvent('window'); ready.catch(() => {});
  await app.evaluate(async ({ app, BrowserWindow }, fixture) => {
    BrowserWindow.getAllWindows()[0].hide();
    const win = new BrowserWindow({ width: 390, height: 844, minWidth: 320, minHeight: 440, frame: false, show: false,
      webPreferences: { preload: fixture.preload, nodeIntegration: false, contextIsolation: true, sandbox: false,
        backgroundThrottling: false, additionalArguments: ['--mica-layout-fixture=' + fixture.file] } });
    globalThis.csvFixture.layoutWindowId = win.id;
    await win.loadFile(app.getAppPath() + '/dist/index.html'); win.showInactive();
  }, { preload: path.join(root, 'scripts/bookmark-layout-preload.cjs'), file: layoutFile });
  chrome = await ready; chrome.setDefaultTimeout(10000);
  await chrome.locator('.platform-android').waitFor();
  await chrome.getByTestId('mobile-menu').click();
  await chrome.getByTestId('drawer-credentials').click();
  await layout(390,844,'android-phone',true);
  await layout(820,1180,'android-portrait',true);
  await layout(1180,820,'android-landscape',true);
}

(async () => {
  let app, version;
  try {
    app = await launch();
    version = await app.evaluate(({ app }) => app.getVersion());
    assert.equal(version, require('../package.json').version);
    await check(app); await app.close(); app = null;
    for (let round = 0; round < 2; round++) {
      app = await launch();
      const chrome = await app.firstWindow();
      await chrome.getByTestId('start-page').waitFor();
      const state = await chrome.evaluate(() => window.mica.invoke('snapshot'));
      assert.equal(state.credentials.length, 556); assert.equal(state.credentialsLocked, false);
      assert.equal(state.credentials.filter(row => row.username.startsWith('bulk-user-')).length, 553);
      assert.ok(!JSON.stringify(state).includes(secret));
      await app.close(); app = null;
    }
    const asar = executable && path.join(path.dirname(path.resolve(executable)), 'resources/app.asar');
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ version,
      executable: executable ? path.resolve(executable) : 'source',
      asarSha256: asar ? crypto.createHash('sha256').update(fs.readFileSync(asar)).digest('hex') : null,
      windowsNativeChecks: true, imported: 2, conflictsPreserved: true, canceledWithoutWrite: true,
      osEncryptionVerified: true, coldStarts: 2, layouts: 5, androidLayoutOnly: true,
      recoveredAfterOldLimit: 53, duplicatesAfterOldLimit: 500, totalCredentials: 556, listPageSize: 60,
      nativeDialogSelection: 'fixture', externalNetwork: false }, null, 2));
    console.log('MICA_CREDENTIAL_CSV_UI_OK imported=2 duplicate=1 conflict=1 invalid=1 recovered=53 retained=500 total=556 pageSize=60 cancel=unchanged encryption=OS coldStarts=2 layouts=5');
  } finally {
    if (app) await app.close();
    assert.equal(path.dirname(profile), os.tmpdir());
    assert.equal(fs.realpathSync(profile).toLowerCase(), profile.toLowerCase());
    assert.ok(path.basename(profile).startsWith('mica-csv-ui-'));
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  }
})().catch(error => { console.error(error.stack || error.message); process.exitCode = 1; });
