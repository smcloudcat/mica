// Real Win32 snap acceptance on isolated temporary profiles. Never touches the daily Mica profile.
// Prerequisite: npm run build. Usage:
//   node scripts/windows-snap-audit.cjs
//   node scripts/windows-snap-audit.cjs --scales=1.5 --drag
// --scales accepts native (system DPI, 125% on the reference machine), 1, 1.5 (renderer --force-device-scale-factor).
// Forced DPR is NOT a substitute for changing Windows Settings > Display > Scale (which needs a separate session).
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { execFileSync } = require('node:child_process');
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const helper = path.join(__dirname, 'windows-snap-audit.ps1');
const dialogHelper = path.join(__dirname, 'native-dialog.ps1');
const fixture = path.join(root, 'tests', 'fixtures', 'backup-personalization.json');
const sleep = ms => new Promise(resolve => setTimeout(resolve, ms));

if (process.platform !== 'win32') throw new Error('windows-snap-audit only runs on Windows.');
if (!fs.existsSync(path.join(root, 'dist', 'index.html'))) throw new Error('Run npm run build before windows-snap-audit.');
if (!fs.existsSync(dialogHelper)) throw new Error('Missing native dialog helper: ' + dialogHelper);

const scaleArg = process.argv.find(arg => arg.startsWith('--scales='));
const scales = scaleArg ? scaleArg.slice('--scales='.length).split(',') : ['native', '1', '1.5'];
const withDrag = process.argv.includes('--drag');
for (const value of scales) {
  if (!['native', '1', '1.5'].includes(value)) throw new Error('Unsupported --scales entry: ' + value);
}

function runHelper(script, args) {
  return execFileSync('powershell.exe', ['-NoProfile', '-NonInteractive', '-File', script, ...args.map(String)], {
    windowsHide: true, timeout: 25000, encoding: 'utf8', maxBuffer: 4 * 1024 * 1024,
  });
}

async function runCase(scaleLabel, side, actionKind) {
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-snap-audit-'));
  assert.ok(profile.startsWith(path.join(os.tmpdir(), 'mica-snap-audit-')));
  const seedTime = Date.now();
  fs.writeFileSync(path.join(profile, 'search-queries.json'), JSON.stringify([
    { text: '半屏 mica-42 本地搜索记录', time: seedTime },
  ]), { flag: 'wx' });

  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  const args = [root, '--user-data-dir=' + profile];
  if (scaleLabel !== 'native') args.push('--force-device-scale-factor=' + scaleLabel);
  const app = await _electron.launch({ args, cwd: root, env, timeout: 25000 });
  const proc = app.process();
  let page;
  try {
    page = await app.firstWindow();
    page.setDefaultTimeout(6500);
    await page.waitForSelector('[data-testid="start-page"]');
    assert.equal(await app.evaluate(({ app: electronApp }) => electronApp.getPath('userData')), profile);

    const geometry = await app.evaluate(({ BrowserWindow }) => {
      const win = BrowserWindow.getAllWindows()[0];
      win.setContentBounds({ x: 88, y: 42, width: 1050, height: 585 });
      win.focus();
      return { pid: process.pid, hwnd: win.getNativeWindowHandle().readUInt32LE(), minimum: win.getMinimumSize() };
    });
    assert.deepEqual(geometry.minimum, [632, 560], 'Windows minimum must stay at snap-safe 632×560');

    const native = async action => {
      await app.evaluate(({ BrowserWindow }) => {
        const win = BrowserWindow.getAllWindows()[0];
        win.setAlwaysOnTop(true);
        win.moveTop();
      });
      try {
        return JSON.parse(runHelper(helper, [geometry.pid, geometry.hwnd, action]));
      } finally {
        await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setAlwaysOnTop(false)).catch(() => {});
      }
    };

    const layout = () => page.evaluate(() => {
      const sidebar = document.querySelector('.sidebar');
      return {
        w: innerWidth, h: innerHeight, dpr: devicePixelRatio,
        bodyWidth: document.documentElement.scrollWidth,
        sidebarVisible: getComputedStyle(sidebar).visibility === 'visible',
        sidebarWidth: sidebar.getBoundingClientRect().width,
      };
    });

    await sleep(300);
    const before = await layout();
    const action = (actionKind === 'drag' ? 'drag' : '') + side;
    const phys = await native(action);
    const area = phys.area;
    const halfWidth = Math.round(area[2] / 2 - area[0]);
    const expectedFrame = side === 'left'
      ? [area[0], area[1], area[0] + halfWidth, area[3]]
      : [area[2] - halfWidth, area[1], area[2], area[3]];
    assert.deepEqual(phys.frame, expectedFrame, `${scaleLabel} ${side} ${actionKind}: visible frame`);

    const half = await layout();
    assert.equal(half.bodyWidth, half.w);
    assert.equal(half.dpr, before.dpr);
    assert.ok(Math.abs(half.w * half.dpr - (phys.client[2] - phys.client[0])) <= 2, 'client CSS width matches Win32 client width');
    console.log(`MICA_SNAP_GEOMETRY_OK scale=${scaleLabel} mode=${actionKind} side=${side} frame=${phys.frame.join(',')} clientCss=${half.w}x${half.h} dpr=${half.dpr}`);

    const id = name => page.getByTestId(name);
    const hitInfo = locator => locator.evaluate(el => {
      const r = el.getBoundingClientRect();
      const at = document.elementFromPoint(r.left + r.width / 2, r.top + r.height / 2);
      return {
        w: Math.round(r.width), h: Math.round(r.height),
        ok: !el.disabled && r.left >= 0 && r.top >= 0 && r.right <= innerWidth + 0.5 && r.bottom <= innerHeight + 0.5
          && !!at && el.contains(at),
      };
    });
    const checkHit = async locator => {
      const info = await hitInfo(locator);
      assert.ok(info.ok, 'Element not hit-testable: ' + JSON.stringify(info));
      return info;
    };
    const centerCheck = async locator => {
      await locator.evaluate(el => el.scrollIntoView({ block: 'center', behavior: 'instant' }));
      await sleep(200);
      return checkHit(locator);
    };
    const assertNoOverflow = async label => {
      const bad = await page.evaluate(() => Array.from(document.querySelectorAll(
        '.app,.toolbar,.address-bar,.window-controls,.toolbar-actions,.panel-page,.settings-home,.backup-categories,.backup-categories label,.backup-step-actions,.backup-receipt,.start-page,.quick-links,.sidebar.open'
      )).filter(el => el.scrollWidth > el.clientWidth + 1 || el.getBoundingClientRect().right > innerWidth + 1)
        .map(el => String(el.className)));
      assert.deepEqual(bad, [], `${label} overflow: ${bad.join(',')}`);
    };

    const controls = page.locator('.window-controls button');
    assert.equal(await controls.count(), 3);
    for (let i = 0; i < 3; i++) {
      const size = await checkHit(controls.nth(i));
      assert.deepEqual([size.w, size.h], [36, 36]);
    }
    assert.equal(await page.locator('.mobile-bottom').count(), 0);
    await assertNoOverflow('half home');

    const address = page.locator('.address-bar input');
    await checkHit(address);
    await address.click();
    await page.keyboard.insertText('半屏 mica-42');
    assert.equal(await address.inputValue(), '半屏 mica-42');
    await id('address-menu').waitFor();
    await assertNoOverflow('address suggestions');
    await page.keyboard.press('Escape');
    assert.equal(await address.inputValue(), '');

    await id('more-menu-button').click();
    await id('more-settings').waitFor();
    await page.keyboard.press('Escape');
    await sleep(140);
    assert.equal(await page.evaluate(() => document.activeElement?.getAttribute('data-testid')), 'more-menu-button');

    const usesDrawer = half.w <= 820;
    if (usesDrawer) {
      assert.equal(half.sidebarVisible, false, 'closed drawer stays hidden');
      await id('mobile-menu').focus();
      await page.keyboard.press('Shift+Tab');
      assert.equal(await page.evaluate(() => !!document.activeElement?.closest('.sidebar')), false, 'Shift+Tab skips closed drawer');
      await id('mobile-menu').click();
      await sleep(360);
      await checkHit(id('open-tab-overview'));
      await assertNoOverflow('drawer');
      await page.keyboard.press('Escape');
      await sleep(240);
      assert.equal(await page.evaluate(() => document.activeElement?.getAttribute('data-testid')), 'mobile-menu');
    } else {
      assert.equal(half.sidebarVisible, true);
    }

    const settingsButton = page.locator('.sidebar button[title="设置"]');
    if (usesDrawer) {
      await id('mobile-menu').click();
      await sleep(370);
    }
    await checkHit(settingsButton);
    await settingsButton.click();
    await id('settings-home').waitFor();
    await assertNoOverflow('settings');
    await page.locator('.close-panel').click();
    await sleep(280);
    const focusAfterClose = await page.evaluate(() => {
      const el = document.activeElement;
      const r = el.getBoundingClientRect();
      return { testId: el.getAttribute('data-testid'), inSidebar: !!el.closest('.sidebar'), left: r.left, right: r.right };
    });
    assert.ok(focusAfterClose.left >= 0 && focusAfterClose.right <= half.w, 'focus returned offscreen: ' + JSON.stringify(focusAfterClose));
    if (usesDrawer) assert.equal(focusAfterClose.testId, 'mobile-menu');
    else assert.equal(focusAfterClose.inSidebar, true);
    console.log(`MICA_SNAP_UI_OK scale=${scaleLabel} side=${side} mode=${actionKind} nav=${usesDrawer ? 'drawer' : 'sidebar'} focus=left:${Math.round(focusAfterClose.left)}`);

    // Real OS file picker (UIA + BM_CLICK, no global keyboard/mouse injection).
    await id('more-menu-button').click();
    await id('more-settings').click();
    await id('settings-group-migration').click();
    await id('backup-settings').waitFor();
    const pickFixture = async () => {
      await centerCheck(id('backup-import-pick'));
      await id('backup-import-pick').click({ noWaitAfter: true });
      await sleep(450);
      runHelper(dialogHelper, [geometry.pid, fixture, 'open']);
      await id('backup-preview-result').waitFor();
    };
    await pickFixture();
    assert.equal(await id('restore-category-startSettings').isChecked(), false);
    await id('restore-category-startSettings').check();
    await id('restore-category-scripts').uncheck();
    await centerCheck(id('backup-apply'));
    assert.equal(await id('backup-apply').innerText(), '替换首页');
    await assertNoOverflow('replace preview');
    await centerCheck(id('backup-preview-result').locator('button.subtle'));
    await id('backup-preview-result').locator('button.subtle').click();
    await id('backup-import-pick').waitFor();
    assert.equal(await page.evaluate(() => localStorage.getItem('mica.start.v1')), null, 'cancelled home replacement must not write start settings');

    await pickFixture();
    assert.equal(await id('backup-apply').innerText(), '合并导入');
    await centerCheck(id('backup-apply'));
    await id('backup-apply').click();
    await id('backup-receipt').waitFor();
    assert.match(await id('backup-receipt').innerText(), /新增 2/);
    await centerCheck(id('backup-done'));
    await assertNoOverflow('receipt');
    await id('backup-done').click();
    await id('backup-import-pick').waitFor();
    await page.locator('.close-panel').click();
    await id('start-page').waitFor();
    console.log(`MICA_SNAP_BACKUP_OK scale=${scaleLabel} side=${side} mode=${actionKind} cancelHome=unchanged mergeScripts=2 receipt=done`);

    const windowState = () => app.evaluate(({ BrowserWindow }) => {
      const win = BrowserWindow.getAllWindows()[0];
      return [win.isMinimized(), win.isMaximized()];
    });
    await controls.first().click();
    await sleep(380);
    assert.deepEqual(await windowState(), [true, false]);
    await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].restore());
    await sleep(480);
    assert.deepEqual(await windowState(), [false, false]);
    assert.equal((await layout()).w, half.w, 'unminimize keeps snapped width');

    await controls.nth(1).click();
    await sleep(480);
    assert.deepEqual(await windowState(), [false, true]);
    await controls.nth(1).click();
    await sleep(560);
    assert.deepEqual(await windowState(), [false, false]);
    const restored = await layout();
    assert.ok(Math.abs(restored.w - before.w) <= 2, `restore returns to pre-snap width: ${restored.w} vs ${before.w}`);
    assert.equal(restored.sidebarWidth, before.sidebarWidth, 'sidebar collapsed preference preserved');

    const closed = app.waitForEvent('close', { timeout: 8000 });
    await controls.last().click().catch(error => {
      if (!/closed/i.test(error.message)) throw error;
    });
    await closed;
    await sleep(250);
    assert.equal(proc.exitCode, 0);
    console.log(`MICA_SNAP_WINDOW_OK scale=${scaleLabel} side=${side} mode=${actionKind} minimize=kept maximize=restored close=exit0`);
  } finally {
    await app.close().catch(() => {});
    if (fs.existsSync(profile) && path.resolve(profile).startsWith(path.resolve(os.tmpdir()) + path.sep + 'mica-snap-audit-')) {
      fs.rmSync(profile, { recursive: true, force: true });
    }
  }
}

(async () => {
  let count = 0;
  for (const kind of withDrag ? ['key', 'drag'] : ['key']) {
    for (const scale of scales) {
      for (const side of ['left', 'right']) {
        await runCase(scale, side, kind);
        count++;
      }
    }
  }
  console.log(`MICA_WINDOWS_SNAP_AUDIT_OK cases=${count}`);
})().catch(error => {
  console.error('MICA_WINDOWS_SNAP_AUDIT_FAILED', error?.stack || error);
  process.exitCode = 1;
});
