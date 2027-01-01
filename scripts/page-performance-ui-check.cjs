// Offline, serial measurements on an owned Win32 desktop and disposable profiles.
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
const output = path.resolve(arg('--out') || '.workbuddy/page-performance-source');
const expectation = arg('--expect') || 'delta';
assert.ok(['baseline', 'delta'].includes(expectation));
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; the input desktop must remain untouched.');
const hash = bytes => crypto.createHash('sha256').update(bytes).digest('hex');
const digest = file => hash(fs.readFileSync(file));
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const keys = ['bookmarks', 'history', 'searchQueries'];
const times = values => {
  const sorted = [...values].sort((a, b) => a - b);
  return { samples: values, p50: sorted[Math.ceil(sorted.length * .5) - 1], p95: sorted[Math.ceil(sorted.length * .95) - 1] };
};
const fixture = '<!doctype html><meta name="viewport" content="width=device-width"><title>Long page fixture</title>' +
  '<style>*{box-sizing:border-box}body{margin:0;background:#eef3f0;color:#26372f;font:16px system-ui}' +
  'header{position:sticky;top:0;padding:12px;background:#17624d;color:white;z-index:1}input{max-width:100%;width:180px}output{display:block;overflow-wrap:anywhere}' +
  'main{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(250px,100%),1fr));gap:12px;padding:16px}' +
  'article{padding:16px;border:1px solid #84998c;min-width:0}p{overflow-wrap:anywhere}canvas{display:block;width:100%;height:100px}</style>' +
  '<header>Long page fixture <input aria-label="Fixture input"><output>Ready</output><canvas width="800" height="100"></canvas></header><main>' +
  Array.from({ length: 2400 }, (_, i) => '<article><h2>Record ' + i + '</h2><p>Responsive content for scrolling and input.</p><ul><li>Alpha</li><li>Beta</li></ul></article>').join('') +
  '</main><script>window.framesDrawn=0;function draw(){const c=document.querySelector("canvas").getContext("2d");c.fillStyle="#dc6173";c.fillRect(0,0,800,100);c.fillStyle="#17624d";c.fillRect((framesDrawn++*5)%760,10,40,80);requestAnimationFrame(draw)}draw();' +
  'window.armInput=()=>{const input=document.querySelector("input");input.focus();window.inputResult=new Promise(resolve=>input.addEventListener("input",()=>{const start=performance.now();document.querySelector("output").textContent=input.value;requestAnimationFrame(()=>requestAnimationFrame(()=>resolve(performance.now()-start)))},{once:true}))};</script>';

async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Keep earlier receipts');
  fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir()), rounds = [], images = {};
  let identity;
  for (let round = 1; round <= 2; round++) {
    const profile = fs.mkdtempSync(path.join(temp, 'mica-page-performance-'));
    const now = 1800000000000;
    const bookmarks = Array.from({ length: 2000 }, (_, i) => ({ url: `https://bookmark${i}.example/`, title: 'Bookmark ' + i, time: now - i }));
    const history = Array.from({ length: 5000 }, (_, i) => ({ url: `https://history${i}.example/`, title: 'History ' + i, time: now - i, visits: i % 9 + 1 }));
    const searchQueries = Array.from({ length: 500 }, (_, i) => ({ text: 'synthetic query ' + i, time: now - i }));
    const tabs = Array.from({ length: 12 }, (_, i) => ({ id: crypto.randomUUID(), title: i ? 'Saved ' + i : 'Home', url: i ? `https://render.example/long-${i}` : 'mica://newtab' }));
    fs.writeFileSync(path.join(profile, 'browser.json'), JSON.stringify({ bookmarks, settings: { theme: 'light', restoreSession: true } }));
    fs.writeFileSync(path.join(profile, 'history.json'), JSON.stringify(history));
    fs.writeFileSync(path.join(profile, 'search-queries.json'), JSON.stringify(searchQueries));
    fs.writeFileSync(path.join(profile, 'session.json'), JSON.stringify({ schemaVersion: 2, activeId: tabs[0].id, tabs }));
    let app;
    const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
      args: [...(executablePath ? [] : [root]), '--user-data-dir=' + profile, '--disable-renderer-backgrounding', '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
    const close = async () => { const owned = app; app = null; await owned.close(); };
    const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
    const pageData = (url, code) => app.evaluate(async ({ webContents }, [url, code]) => {
      const wc = webContents.getAllWebContents().find(wc => wc.getURL() === url);
      if (!wc) throw new Error('Missing fixture page');
      return wc.executeJavaScript(code);
    }, [url, code]);
    const ready = async () => {
      assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
      const page = await app.firstWindow(); page.setDefaultTimeout(15000);
      await page.getByTestId('start-page').waitFor({ timeout: 25000 });
      await app.evaluate(({ BrowserWindow }) => { const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320, 480); win.setSize(1230, 930); });
      return page;
    };
    const verifyLibraries = async page => {
      await page.getByTitle('我的收藏', { exact: true }).click(); await page.getByTestId('library-bookmarks').waitFor();
      await page.getByTestId('library-bookmarks').getByText('Bookmark 0', { exact: true }).waitFor();
      await page.locator('.library-summary').getByText('共 2000 条', { exact: true }).waitFor();
      await page.getByTitle('浏览足迹', { exact: true }).click();
      await page.getByText('History 0', { exact: true }).waitFor();
      await page.locator('.library-summary').getByText('共 5000 条', { exact: true }).waitFor();
      await page.getByTestId('history-tab-queries').click();
      await page.getByTestId('search-query-list').getByText('synthetic query 0', { exact: true }).waitFor();
      await page.locator('.library-summary').getByText('共 500 条', { exact: true }).waitFor();
      await page.getByLabel('返回浏览', { exact: true }).click();
    };
    const attachment = async url => {
      const value = await app.evaluate(({ BrowserWindow, webContents }, url) => {
        const children = BrowserWindow.getAllWindows()[0].contentView.children;
        return { attached: children.filter(v => v.webContents && !v.webContents.isDestroyed()).map(v => ({ url: v.webContents.getURL(), bounds: v.getBounds() })),
          loaded: webContents.getAllWebContents().filter(wc => wc.getURL().startsWith('https://render.example/long-')).length };
      }, url);
      assert.equal(value.attached.length, 1, 'Only the active native page may be attached');
      assert.equal(value.attached[0].url, url); assert.ok(value.attached[0].bounds.width > 250);
      return value;
    };
    try {
      app = await launch(); let page = await ready();
      const initial = await invoke('snapshot');
      assert.deepEqual(initial.bookmarks, bookmarks); assert.deepEqual(initial.history, history); assert.deepEqual(initial.searchQueries, searchQueries);
      assert.equal(initial.tabs.length, 12); assert.equal(initial.tabs.filter(t => t.sleeping).length, 11);
      if (expectation === 'delta') assert.deepEqual(initial.build, JSON.parse(fs.readFileSync(path.join(root, 'dist/build-info.json'), 'utf8')));
      if (identity) assert.deepEqual(initial.build, identity); else identity = initial.build;
      await verifyLibraries(page);
      await app.evaluate(async ({ session, BrowserWindow }, body) => {
        await session.fromPartition('persist:mica-browser-v1').protocol.handle('https', () => new Response(body, { headers: { 'Content-Type': 'text/html; charset=utf-8' } }));
        const wc = BrowserWindow.getAllWindows()[0].webContents, send = wc.send;
        globalThis.pageMetrics = [];
        wc.send = function(channel, event) {
          if (channel === 'mica:event' && event?.type === 'snapshot') globalThis.pageMetrics.push({ bytes: Buffer.byteLength(JSON.stringify(event.data)), arrays: ['bookmarks', 'history', 'searchQueries'].filter(key => Object.hasOwn(event.data, key)) });
          return send.call(this, channel, event);
        };
      }, fixture);
      await page.evaluate(() => { window.fixtureEvents = []; window.mica.onEvent(event => { if (event.type === 'snapshot') window.fixtureEvents.push(event.data); }); });
      const activeUrl = tabs[3].url;
      const loads = [];
      for (let index = 1; index <= 3; index++) {
        const start = performance.now(); await invoke('switchTab', { id: tabs[index].id });
        await page.waitForTimeout(200);
        await assert.doesNotReject(() => pageData(tabs[index].url, 'document.querySelectorAll("article").length').then(count => assert.equal(count, 2400)));
        await attachment(tabs[index].url); loads.push(performance.now() - start);
      }
      assert.equal((await attachment(activeUrl)).loaded, 3);
      assert.equal((await invoke('snapshot')).tabs.filter(t => t.sleeping).length, 8);
      await invoke('setTabMuted', { id: tabs[3].id, muted: false });
      await page.waitForTimeout(400);
      await app.evaluate(() => { globalThis.pageMetrics = []; });
      const invokes = [];
      for (let i = 0; i < 20; i++) {
        const start = performance.now(); await invoke('setTabMuted', { id: tabs[3].id, muted: i % 2 === 0 }); invokes.push(performance.now() - start);
      }
      await page.waitForTimeout(100);
      const messages = await app.evaluate(() => globalThis.pageMetrics);
      assert.ok(messages.length >= 20);
      for (const message of messages) assert.deepEqual(message.arrays, expectation === 'baseline' ? keys : []);
      const full = await invoke('snapshot'); assert.deepEqual(full.bookmarks, bookmarks); assert.deepEqual(full.searchQueries, searchQueries); assert.equal(full.history.length, 5000);
      // Reload the trusted chrome UI while the native page remains alive; its first push must repopulate libraries.
      await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].webContents.reload());
      await page.waitForLoadState('domcontentloaded'); await page.getByTitle('我的收藏', { exact: true }).waitFor();
      await verifyLibraries(page); await page.waitForTimeout(200); await attachment(activeUrl);
      const inputToFrames = [], widths = [];
      for (const width of [1230, 632, 390]) {
        const win = await app.browserWindow(page); await win.evaluate((win, width) => win.setSize(width, 900), width); await page.waitForTimeout(200);
        const frameStart = await pageData(activeUrl, 'window.framesDrawn');
        for (const ratio of [0, .5, 1]) {
          await pageData(activeUrl, `scrollTo(0,(document.documentElement.scrollHeight-innerHeight)*${ratio});void 0`); await page.waitForTimeout(80);
          const layout = await pageData(activeUrl, '({y:scrollY,max:document.documentElement.scrollHeight-innerHeight,overflow:document.documentElement.scrollWidth>innerWidth,frames:framesDrawn})');
          assert.equal(layout.overflow, false); assert.ok(Math.abs(layout.y - layout.max * ratio) <= 2); assert.ok(layout.frames > frameStart);
        }
        const savedScroll = await pageData(activeUrl, 'scrollY');
        await invoke('switchTab', { id: tabs[2].id }); await page.waitForTimeout(100); await attachment(tabs[2].url);
        await invoke('switchTab', { id: tabs[3].id }); await page.waitForTimeout(100); await attachment(activeUrl);
        assert.equal(await pageData(activeUrl, 'scrollY'), savedScroll);
        for (let sample = 0; sample < 10; sample++) {
          await pageData(activeUrl, 'window.armInput();void 0');
          await app.evaluate(async ({ webContents }, url) => {
            const wc = webContents.getAllWebContents().find(wc => wc.getURL() === url); wc.debugger.attach('1.3');
            try { await wc.debugger.sendCommand('Input.insertText', { text: 'a' }); } finally { wc.debugger.detach(); }
          }, activeUrl);
          const value = await pageData(activeUrl, 'window.inputResult'); assert.ok(Number.isFinite(value) && value >= 0); inputToFrames.push(value);
        }
        const capture = await app.evaluate(async ({ webContents }, url) => {
          const wc = webContents.getAllWebContents().find(wc => wc.getURL() === url), image = await wc.capturePage(), bytes = image.getBitmap(); let pink = 0, green = 0;
          for (let i = 0; i < bytes.length; i += 16) {
            if (Math.abs(bytes[i] - 115) < 5 && Math.abs(bytes[i + 1] - 97) < 5 && Math.abs(bytes[i + 2] - 220) < 5) pink++;
            if (Math.abs(bytes[i] - 77) < 5 && Math.abs(bytes[i + 1] - 98) < 5 && Math.abs(bytes[i + 2] - 23) < 5) green++;
          }
          wc.debugger.attach('1.3'); let heap;
          try { heap = await wc.debugger.sendCommand('Runtime.getHeapUsage'); } finally { wc.debugger.detach(); }
          return { pink, green, png: image.toPNG().toString('base64'), heap };
        }, activeUrl);
        assert.ok(capture.pink > 500 && capture.green > 500, 'Native page pixels must be visible');
        const name = `long-page-r${round}-${width}.png`, file = path.join(output, name); fs.writeFileSync(file, Buffer.from(capture.png, 'base64')); images[name] = digest(file);
        widths.push({ width, scrollRetained: true, animationFrames: await pageData(activeUrl, 'window.framesDrawn'), heap: capture.heap });
      }
      const memory = await app.evaluate(({ app }) => app.getAppMetrics().map(({ type, memory }) => ({ type, memory })));
      await invoke('switchTab', { id: tabs[0].id }); await page.waitForTimeout(100);
      const saved = await invoke('snapshot'), savedHash = hash(JSON.stringify(keys.map(key => saved[key])));
      await close();
      for (let cold = 1; cold <= 2; cold++) {
        app = await launch(); page = await ready(); const value = await invoke('snapshot');
        assert.equal(hash(JSON.stringify(keys.map(key => value[key]))), savedHash); assert.equal(value.tabs.length, 12);
        await verifyLibraries(page);
        if (cold === 1) await close();
      }
      rounds.push({ round, counts: { bookmarks: 2000, history: 5000, searchQueries: 500, tabs: 12, loadedPages: 3 },
        snapshotMessages: messages.length, snapshotBytes: messages.reduce((sum, message) => sum + message.bytes, 0), messages,
        muteInvokeMs: times(invokes), pageActivationMs: loads, inputEventToTwoFramesMs: times(inputToFrames), widths, memory, coldStartRounds: 2 });
    } finally {
      if (app) await close();
      const owned = fs.realpathSync(profile); assert.equal(path.dirname(owned), temp); assert.ok(path.basename(owned).startsWith('mica-page-performance-'));
      fs.rmSync(owned, { recursive: true, force: true });
    }
  }
  fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ at: new Date().toISOString(), version: identity.version,
    buildId: identity.id, sourceSha256: identity.sourceSha256, executable: executablePath || null,
    asarSha256: executablePath ? digest(path.join(path.dirname(executablePath), 'resources/app.asar')) : null,
    expectation, buildIdentity: true, libraryDelta: expectation === 'delta', fullSnapshot: true, chromeReload: true, lazyTabs: true,
    responsivePage: true, scrollRetention: true, animatedPage: true, pagePixelCheck: true, scopedInput: true,
    repeatedColdStart: true, coldStartRounds: 2, measurementRounds: 2, rounds, images,
    measurementBoundary: 'Synthetic offline pages; occlusion throttling disabled for this test only. Input event to two animation frames, not physical input latency. Memory is observational, not a leak or power budget.',
    dailyProfileUsed: false, externalNetwork: false, globalInput: false }, null, 2), { flag: 'wx' });
  console.log('MICA_PAGE_PERFORMANCE_OK expectation=' + expectation + ' rounds=2 tabs=12 loaded=3 widths=1230,632,390 coldStarts=2');
}
main().catch(error => { console.error('MICA_PAGE_PERFORMANCE_FAILED', error.stack); process.exitCode = 1; });
