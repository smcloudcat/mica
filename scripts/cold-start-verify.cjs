// Run with --exe=<installed Mica.exe> and optionally --seed-exe=<old Mica.exe>
// or --backup-dir=<read-only pre-upgrade JSON backup>. Never restore a live tab.
const assert = require('node:assert/strict');
const { isDeepStrictEqual, promisify } = require('node:util');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const execFile = promisify(require('node:child_process').execFile);
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const fixture = path.join(root, 'tests/fixtures/cold-start-library.json');
const option = name => process.argv.slice(2).find(arg => arg.startsWith(name + '='))?.slice(name.length + 1);
const target = option('--exe');
const seed = option('--seed-exe');
const backup = option('--backup-dir');
const seedFixture = process.argv.includes('--seed-fixture');
const ciStage = option('--ci-stage');
const vmTrial = process.argv.includes('--disposable-vm');
const installerMarker = option('--installer-marker');
const expectedVersion = option('--version') || require('../package.json').version;
const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE;
delete env.NODE_OPTIONS;
const keys = ['bookmarks', 'history', 'searchQueries'];

function readLibrary(dir) {
  const read = file => JSON.parse(fs.readFileSync(path.join(dir, file), 'utf8'));
  return { bookmarks: read('browser.json').bookmarks, history: read('history.json'), searchQueries: read('search-queries.json') };
}

function seedLibrary(profile, data) {
  // Copy only the three collections once. No settings, session, cookies or scripts.
  for (const [name, rows] of [['browser.json', { bookmarks: data.bookmarks }], ['history.json', data.history], ['search-queries.json', data.searchQueries]]) {
    fs.writeFileSync(path.join(profile, name), JSON.stringify(rows), { flag: 'wx', mode: 0o600 });
  }
}

function compare(actual, expected, label) {
  for (const key of keys) {
    // Never include personal rows or URLs in assertion diffs.
    assert.ok(isDeepStrictEqual(actual[key], expected[key]), `${label}: ${key} records changed`);
  }
}

async function withWindow(profile, exe, version, run) {
  const executablePath = exe && path.resolve(exe);
  const app = await _electron.launch({ executablePath, cwd: exe ? path.dirname(executablePath) : root,
    args: [...(exe ? [] : [root]), '--user-data-dir=' + profile], env, timeout: 25000 });
  try {
    const info = await app.evaluate(({ app }) => ({ path: app.getPath('userData'), version: app.getVersion(), pid: process.pid }));
    assert.equal(path.resolve(info.path), profile, 'Not using the isolated profile');
    assert.equal(info.version, version, 'Unexpected binary version');
    const page = await app.firstWindow({ timeout: 15000 });
    page.setDefaultTimeout(10000);
    await page.getByTestId('start-page').waitFor();
    if (run === importFixture) await app.evaluate(({ BrowserWindow }) => {
      const win = BrowserWindow.getAllWindows()[0];
      win.setBounds({ x: 80, y: 40, width: 1180, height: 820 });
      win.focus();
    });
    await run(page, info.pid);
  } finally {
    await app.close();
  }
}

async function importFixture(page, pid) {
  const id = name => page.getByTestId(name);
  await id('more-menu-button').click();
  await id('more-settings').click();
  await id('settings-group-migration').click();
  await id('backup-import-pick').click({ noWaitAfter: true });
  await execFile('powershell.exe', ['-NoProfile', '-NonInteractive', '-File', path.join(__dirname, 'native-dialog.ps1'),
    String(pid), fixture, 'open'], { windowsHide: true, timeout: 25000 });
  await id('backup-preview-result').waitFor();
  await id('backup-apply').click();
  await id('backup-receipt').waitFor();
}

async function checkSnapshot(page, expected) {
  const snapshot = await page.evaluate(async () => {
    const s = await window.mica.invoke('snapshot');
    return { bookmarks: s.bookmarks, history: s.history, searchQueries: s.searchQueries,
      revisions: [s.bookmarkRevision, s.historyRevision, s.searchQueryRevision] };
  });
  assert.deepEqual(snapshot.revisions, [0, 0, 0], 'Native library changed before inspection');
  compare(snapshot, expected, 'native snapshot');
}

async function checkPanel(panel, key, expected) {
  const summary = panel.locator('.library-summary > span');
  assert.equal(await summary.textContent(), `共 ${expected.length} 条`, `${key} count`);
  const more = panel.locator('.library-more');
  while (await more.count()) {
    const before = await panel.locator('.collection-item').count();
    await more.click();
    assert.ok(await panel.locator('.collection-item').count() > before, 'Pagination stalled');
  }
  const rows = await panel.locator('.collection-item > button:first-child').evaluateAll(buttons => buttons.map(button => ({
    title: button.querySelector('strong').textContent, url: button.title, visits: button.querySelector('em')?.textContent.trim() || ''
  })));
  assert.equal(rows.length, expected.length, `${key} rows`);
  const sorted = [...expected].sort((a, b) => b.time - a.time);
  for (const [i, row] of rows.entries()) {
    const item = sorted[i];
    assert.ok(row.title === (item.text ?? (item.title || item.url)), `${key} title/order mismatch at ${i}`);
    if (key !== 'searchQueries') assert.ok(row.url === item.url, `${key} URL mismatch at ${i}`);
    if (key === 'history') assert.ok(row.visits === (item.visits > 1 ? `访问 ${item.visits} 次` : ''), `Visit count mismatch at ${i}`);
  }
}

async function inspect(page, expected, regression = false) {
  await checkSnapshot(page, expected);
  const shown = regression ? { bookmarks: [], history: [], searchQueries: [] } : expected;
  await page.locator('.side-item[title="我的收藏"]').click();
  await checkPanel(page.getByTestId('library-bookmarks'), 'bookmarks', shown.bookmarks);
  assert.equal(await page.getByTestId('library-export').isEnabled(), !regression);
  await page.locator('.side-item[title="浏览足迹"]').click();
  const panel = page.getByTestId('library-history');
  await checkPanel(panel, 'history', shown.history);
  await panel.getByTestId('history-tab-queries').click();
  await checkPanel(panel, 'searchQueries', shown.searchQueries);
  await checkSnapshot(page, expected);
}

async function checkTwoStarts(profile, expected) {
  const pids = new Set();
  for (const round of [1, 2]) {
    await withWindow(profile, target, expectedVersion, async (page, pid) => {
      assert.ok(!pids.has(pid), 'Expected a separate process for each cold start');
      pids.add(pid);
      await inspect(page, expected);
      console.log('MICA_COLD_START_LIBRARY_OK', `round=${round} pid=${pid} version=${expectedVersion} revisions=0/0/0`,
        keys.map(key => `${key}=${expected[key].length}`).join(' '));
    });
    compare(readLibrary(profile), expected, 'after exit ' + round);
  }
}

async function checkRegression(profile, exe, sample) {
  await withWindow(profile, exe, sample.version, page => inspect(page, sample, true));
  compare(readLibrary(profile), sample, 'old version');
  console.log('MICA_COLD_START_REGRESSION_REPRODUCED', sample.version, 'UI=0/0/0');
}

async function main() {
  assert.ok(!(backup && seed), 'Select either --backup-dir or --seed-exe');
  assert.ok(!seedFixture || (!backup && ciStage === undefined), 'Fixture seeding requires an isolated test profile');
  for (const exe of [target, seed]) if (exe) assert.ok(fs.statSync(exe).isFile(), 'Executable missing');
  const sample = JSON.parse(fs.readFileSync(fixture, 'utf8'));
  // The installer runner owns this profile across two separate invocations. Never remove it here.
  if (ciStage !== undefined) {
    assert.ok(['seed', 'verify'].includes(ciStage) && target && !backup && !seed &&
      /^[a-f0-9]{32}$/.test(installerMarker) && (vmTrial ||
        (env.GITHUB_ACTIONS === 'true' && env.MICA_RUNNER_ENVIRONMENT === 'github-hosted' && env.RUNNER_OS === 'Windows')),
    'Installer stages require the disposable Windows installer runner');
    const guard = path.join(__dirname, 'assert-windows-installer-environment.ps1');
    try {
      await execFile('pwsh.exe', ['-NoProfile', '-NonInteractive', '-File', guard, ...(vmTrial ? ['-DisposableVm'] : [])],
        { windowsHide: true, timeout: 15000 });
    } catch { throw new Error('Installer stages require the disposable Windows installer runner'); }
    const dir = path.join(env.APPDATA, 'mica-browser');
    assert.ok(fs.lstatSync(dir).isDirectory(), 'Expected a real installer runner profile directory');
    const markerFile = path.join(dir, 'mica-ci-preserve.txt');
    assert.ok(fs.lstatSync(markerFile).isFile() && fs.readFileSync(markerFile, 'utf8') === installerMarker, 'Wrong installer runner marker');
    if (ciStage === 'seed') {
      assert.deepEqual(fs.readdirSync(dir), ['mica-ci-preserve.txt'], 'Fixture directory must be empty');
      seedLibrary(dir, sample);
      return checkRegression(dir, target, sample);
    }
    compare(readLibrary(dir), sample, 'installer upgrade');
    await checkTwoStarts(dir, sample);
    console.log('MICA_INSTALLED_UPGRADE_COLD_OK rounds=2');
    return;
  }
  const expected = backup ? readLibrary(backup) : sample;
  for (const key of keys) assert.ok(Array.isArray(expected[key]) && expected[key].length > 0, `Need nonempty ${key}`);
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-cold-start-'));
  try {
    if (backup || seedFixture) {
      seedLibrary(profile, expected);
      if (seedFixture) console.log('MICA_COLD_START_SYNTHETIC_SEED');
    }
    else {
      await withWindow(profile, seed || target, seed ? sample.version : expectedVersion, importFixture);
    }
    compare(readLibrary(profile), expected, 'seed');
    if (seed) await checkRegression(profile, seed, sample);
    await checkTwoStarts(profile, expected);
    if (backup) compare(readLibrary(backup), expected, 'backup');
    console.log('MICA_COLD_START_BEFORE_FIRST_WRITE_OK rounds=2');
    console.log('MICA_COLD_START_ACCEPTANCE_OK rounds=2');
  } finally {
    const resolved = fs.realpathSync(profile);
    if (resolved === profile && path.dirname(resolved) === temp && path.basename(resolved).startsWith('mica-cold-start-')) {
      fs.rmSync(resolved, { recursive: true, maxRetries: 5, retryDelay: 300 });
    } else throw new Error('Unexpected profile location; cleanup refused');
  }
}

main().catch(error => {
  console.error('MICA_COLD_START_FAILED', backup && error.code !== 'ERR_ASSERTION' ? error.name : error.message);
  process.exitCode = 1;
});
