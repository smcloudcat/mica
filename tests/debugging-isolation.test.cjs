const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const cp = require('node:child_process');
const root = path.resolve(__dirname, '..');
const helper = path.join(root, 'scripts/run-isolated-desktop.ps1');

test('background GUI launcher creates a private desktop and only owns its child job', () => {
  const source = fs.readFileSync(helper, 'utf8');
  for (const symbol of ['CreateDesktopW', 'desktop="WinSta0', 'CreateProcessW', 'AssignProcessToJobObject', '0x2000', 'CloseDesktop', 'inputBefore', 'inputAfter', 'privateWindowsObserved']) {
    assert.ok(source.includes(symbol), 'Missing isolated desktop contract: ' + symbol);
  }
  assert.doesNotMatch(source, /SwitchDesktop\s*\(|SendInput\s*\(|SetForegroundWindow\s*\(|Stop-Process|taskkill|cmd\s*\/c/i);
  assert.ok(source.includes("Contains('const MICA_BACKGROUND_TEST = true;')"));
  const ui = fs.readFileSync(path.join(root, 'scripts/bookmark-bar-ui-check.cjs'), 'utf8');
  assert.ok(ui.includes('MICA_TEST_DESKTOP') && ui.includes('user-data-dir=') && ui.includes('app.close()'));
  assert.ok(ui.includes("path.dirname(profile), os.tmpdir()"));
});

test('background GUI launcher rejects non-opted-in scripts before creating a desktop', { skip: process.platform !== 'win32' }, () => {
  const result = cp.spawnSync('pwsh', ['-NoProfile', '-File', helper, '-NodeScript', path.join(root, 'scripts/launch-desktop.cjs')],
    { cwd: root, encoding: 'utf8', windowsHide: true, timeout: 20000 });
  assert.notEqual(result.status, 0);
  assert.match(result.stderr, /Only explicitly opted-in/);
  assert.doesNotMatch(result.stdout, /ISOLATED_DESKTOP_RECEIPT/);
});
