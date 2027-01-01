// Real Windows <-> physical Android tablet backup transfer on an isolated profile.
// Uses the real Win32 common file dialog via native-dialog.ps1; never touches the daily profile.
// Usage: node scripts/windows-cross-transfer.cjs --import=<file> [--import-twice] [--passphrase=<text>]
//        node scripts/windows-cross-transfer.cjs --export=<file> --preset=<all|data|settings> [--passphrase=<text>]
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const dialogHelper = path.join(__dirname, 'native-dialog.ps1');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));
const args = process.argv.slice(2);
const arg = prefix => args.find(a => a.startsWith(prefix))?.slice(prefix.length);
const importFile = arg('--import=');
const exportFile = arg('--export=');
const importTwice = args.includes('--import-twice');
const preset = arg('--preset=') || 'all';
const seedFixture = arg('--seed=');
const passphrase = arg('--passphrase=');
const encrypted = !!passphrase;

if (!importFile && !exportFile) throw new Error('Pass --import=<path> or --export=<path>');
if ((importFile ? 1 : 0) + (exportFile ? 1 : 0) !== 1) throw new Error('Run one direction at a time');
if (importFile && !fs.existsSync(importFile)) throw new Error('Import file missing: ' + importFile);
if (exportFile && fs.existsSync(exportFile)) throw new Error('Refusing to overwrite existing export file: ' + exportFile);
if (seedFixture && !fs.existsSync(seedFixture)) throw new Error('Seed fixture missing: ' + seedFixture);
if (passphrase && passphrase.length < 8) throw new Error('Passphrase must be at least 8 characters');
if (!['all', 'data', 'settings'].includes(preset)) throw new Error('Unsupported --preset: ' + preset);
if (process.platform !== 'win32') throw new Error('Windows only.');
if (!fs.existsSync(path.join(root, 'dist', 'index.html'))) throw new Error('Run npm run build first.');

function runDialog(pid, file, mode) {
  return execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-File', dialogHelper, String(pid), file, mode], {
    windowsHide: true, timeout: 25000, encoding: 'utf8',
  });
}

(async () => {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-cross-transfer-'));
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  const app = await _electron.launch({ args: [root, '--user-data-dir=' + profile], cwd: root, env, timeout: 25000 });
  let page;
  try {
    page = await app.firstWindow();
    page.setDefaultTimeout(10000);
    await page.waitForSelector('[data-testid="start-page"]');
    assert.equal(await app.evaluate(({ app: electronApp }) => electronApp.getPath('userData')), profile);
    const pid = await app.evaluate(() => process.pid);
    const id = name => page.getByTestId(name);
    const openMigration = async () => {
      await id('more-menu-button').click();
      await id('more-settings').click();
      await id('settings-group-migration').click();
      await id('backup-settings').waitFor();
    };

    if (seedFixture) {
      await openMigration();
      await id('backup-import-pick').click({ noWaitAfter: true });
      await sleep(500);
      runDialog(pid, path.resolve(seedFixture), 'open');
      await id('backup-preview-result').waitFor();
      await id('restore-category-scripts').check();
      await id('restore-category-startSettings').check();
      await id('backup-apply').click();
      await id('backup-receipt').waitFor();
      console.log('MICA_WIN_SEED_RECEIPT', (await id('backup-receipt').innerText()).replace(/\s+/g, ' '));
      await id('backup-done').click();
      await id('backup-import-pick').waitFor();
      await page.locator('.close-panel').click();
      await id('start-page').waitFor();
    }

    await app.evaluate(({ BrowserWindow }) => {
      BrowserWindow.getAllWindows()[0].setBounds({ x: 80, y: 40, width: 1180, height: 820 });
    });

    await openMigration();

    if (importFile) {
      const round = async (expectAdded) => {
        await id('backup-import-pick').click({ noWaitAfter: true });
        await sleep(500);
        runDialog(pid, path.resolve(importFile), 'open');
        if (encrypted) {
          await id('restore-passphrase').waitFor();
          await id('restore-passphrase').fill(passphrase);
          await id('backup-preview').click();
        }
        await id('backup-preview-result').waitFor();
        const meta = await id('backup-preview-meta').innerText();
        console.log('MICA_WIN_IMPORT_PREVIEW', meta.replace(/\s+/g, ' '));
        if (expectAdded === 0) {
          for (const category of ['startSettings', 'settings']) {
            const box = id('restore-category-' + category);
            if (await box.count()) await box.uncheck();
          }
        }
        await id('backup-apply').click();
        await id('backup-receipt').waitFor();
        const receipt = (await id('backup-receipt').innerText()).replace(/\s+/g, ' ');
        console.log('MICA_WIN_IMPORT_RECEIPT', receipt);
        if (expectAdded !== null) assert.match(receipt, new RegExp('新增 ' + expectAdded + '\\b'));
        await id('backup-done').click();
        await id('backup-import-pick').waitFor();
        return receipt;
      };
      const first = await round(null);
      if (importTwice) {
        const second = await round(0);
        assert.notEqual(first, second);
      }
      console.log('MICA_WIN_NATIVE_IMPORT_OK file=' + path.basename(importFile) + ' twice=' + importTwice);
    } else {
      await id(encrypted ? 'backup-format-encrypted' : 'backup-format-plain').click();
      if (encrypted) await id('passphrase-input').fill(passphrase);
      await id('export-preset-' + preset).click();
      const estimate = await id('backup-estimate').innerText();
      console.log('MICA_WIN_EXPORT_ESTIMATE', estimate.replace(/\s+/g, ' '));
      await id(encrypted ? 'backup-export-encrypted' : 'backup-export-plain').click({ noWaitAfter: true });
      await sleep(500);
      runDialog(pid, path.resolve(exportFile), 'save');
      await id('backup-message').waitFor();
      const message = await id('backup-message').innerText();
      console.log('MICA_WIN_EXPORT_MESSAGE', message.replace(/\s+/g, ' '));
      assert.ok(fs.existsSync(exportFile), 'export file missing after native save dialog');
      console.log('MICA_WIN_NATIVE_EXPORT_OK file=' + path.basename(exportFile) + ' bytes=' + fs.statSync(exportFile).size);
    }
  } finally {
    await app.close().catch(() => {});
    if (fs.existsSync(profile) && path.resolve(profile).startsWith(path.resolve(os.tmpdir()) + path.sep + 'mica-cross-transfer-')) {
      fs.rmSync(profile, { recursive: true, force: true });
    }
  }
})().catch(error => {
  console.error('MICA_WIN_CROSS_TRANSFER_FAILED', error?.stack || error);
  process.exitCode = 1;
});
