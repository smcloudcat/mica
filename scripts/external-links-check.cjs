const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const http = require('node:http');
const { once } = require('node:events');
const { promisify } = require('node:util');
const execFile = promisify(require('node:child_process').execFile);
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const exe = process.argv.find(arg => arg.startsWith('--exe='))?.slice(6);
const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE;
delete env.NODE_OPTIONS;

let stage = 'launch';
async function main() {
  assert.ok(exe && path.isAbsolute(exe) && fs.statSync(exe).isFile(), 'Provide an absolute packaged --exe path');
  const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-external-links-'));
  const server = http.createServer((req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
    res.end('<!doctype html><title>Mica local browser test</title><h1>External link fixture</h1>');
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const base = `http://127.0.0.1:${server.address().port}`;
  let app;
  try {
    app = await _electron.launch({ executablePath: exe, args: ['--user-data-dir=' + profile, '--', base + '/cold'], env, timeout: 30000 });
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile, 'Isolated profile was not selected');
    const page = await app.firstWindow();
    await page.waitForURL('file://**/dist/index.html', { timeout: 15000 });
    await page.waitForFunction(() => typeof window.mica?.invoke === 'function');
    const snapshot = () => page.evaluate(() => window.mica.invoke('snapshot'));
    async function inspect(url, count) {
      await page.waitForFunction(async ([url, count]) => {
        if (!window.mica) return false;
        const state = await window.mica.invoke('snapshot');
        return state.tabs.length === count && state.tabs.some(t => t.id === state.activeId && t.url === url && !t.loading);
      }, [url, count], { timeout: 15000 });
      const state = await snapshot();
      assert.ok(state.tabs.every(t => !t.isPrivate));
      assert.equal(state.tabs.find(t => t.id === state.activeId).title, 'Mica local browser test');
      return state;
    }
    stage = 'cold';
    const cold = await inspect(base + '/cold', 2);
    const pid = await app.evaluate(() => process.pid);
    stage = 'warm';
    await execFile(exe, ['--user-data-dir=' + profile, '--', base + '/warm'], { env, windowsHide: true, timeout: 15000 });
    const warm = await inspect(base + '/warm', 3);
    assert.equal(await app.evaluate(() => process.pid), pid, 'The owning browser process changed');
    assert.deepEqual(warm.tabs.slice(0, 2).map(t => t.id), cold.tabs.map(t => t.id));
    stage = 'unsafe';
    await execFile(exe, ['--user-data-dir=' + profile, '--', 'javascript:alert(1)', 'file:///C:/private.html'],
      { env, windowsHide: true, timeout: 15000 });
    await page.waitForTimeout(300);
    assert.equal((await snapshot()).tabs.length, 3);
    console.log('MICA_EXTERNAL_LINKS_OK cold=true warm=true sameProcess=true preservedTabs=true unsafeRejected=true');
  } finally {
    if (app) await app.close();
    await new Promise(resolve => server.close(resolve));
  }
}
main().catch(error => { console.error('MICA_EXTERNAL_LINKS_FAILED stage=' + stage, error.message); process.exitCode = 1; });
