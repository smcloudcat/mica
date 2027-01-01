const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const executable = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = path.resolve(process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6) || '.workbuddy/fullscreen-proof');
const expectDenied = process.argv.includes('--expect-denied');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Run through scripts/run-isolated-desktop.ps1; no GUI test was started on the daily desktop.');
const profile = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-fullscreen-ui-'));
fs.writeFileSync(path.join(profile, 'browser.json'), JSON.stringify({ settings: { theme: 'light', restoreSession: false } }));
fs.mkdirSync(output, { recursive: true });
const origin = 'https://fullscreen.mica.example';
const player = `<!doctype html><meta charset="utf-8"><title>Local fullscreen player</title>
<style>html,body{margin:0;background:#ecf2ef;color:#142e26;font:16px system-ui}main{margin:24px}.player{position:relative;width:640px;max-width:100%;background:#123c31}.player:fullscreen{width:100vw;height:100vh}video{display:block;width:100%;height:100%;object-fit:contain}button{position:absolute;right:20px;bottom:20px;padding:12px;background:#fff;border:1px solid #38715e;border-radius:4px;color:#142e26}</style>
<main><h1>Local silent video</h1><div class="player" id="player"><video muted autoplay playsinline></video><button id="fullscreen">Fullscreen</button></div></main>
<script>const canvas=document.createElement('canvas');canvas.width=640;canvas.height=360;const paint=canvas.getContext('2d');let frame=0;
function draw(){frame++;for(const [x,y,color] of [[0,0,'#168673'],[320,0,'#d75965'],[0,180,'#f0ce65'],[320,180,'#598dcc']]){paint.fillStyle=color;paint.fillRect(x,y,320,180)}paint.fillStyle='#ffffff';paint.fillRect(frame%600,150,40,60);requestAnimationFrame(draw)}draw();
const video=document.querySelector('video');video.srcObject=canvas.captureStream(10);video.play().catch(()=>{});
document.querySelector('#fullscreen').onclick=()=>{window.fixtureError='';(document.fullscreenElement?document.exitFullscreen():document.querySelector('#player').requestFullscreen()).catch(error=>window.fixtureError=error.name)};</script>`;
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const pause = ms => new Promise(resolve => setTimeout(resolve, ms));
async function until(probe, message) {
  const end = Date.now() + 12000;
  while (Date.now() < end) { if (await probe()) return; await pause(60); }
  throw new Error(message);
}

async function check(app) {
  assert.equal(path.resolve(await app.evaluate(({ app }) => app.getPath('userData'))), profile);
  const chrome = await app.firstWindow(); chrome.setDefaultTimeout(12000);
  await chrome.getByTestId('start-page').waitFor();
  const invoke = (action, payload = {}) => chrome.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const snapshot = () => invoke('snapshot');
  await app.evaluate(async ({ app, BrowserWindow, session }, fixture) => {
    globalThis.fullscreenFixture = { target: '', external: 0 };
    const ses = session.fromPartition('persist:mica-browser-v1');
    const respond = request => {
      const url = new URL(request.url);
      if (!['fullscreen.mica.example', 'frame.mica.example'].includes(url.hostname)) {
        globalThis.fullscreenFixture.external++; return new Response('', { status: 403 });
      }
      let body = fixture.player;
      if (url.pathname === '/embed' || url.pathname === '/embed-denied') body = '<!doctype html><title>Embedded local player</title><style>body{margin:0;background:#eaf3ef}iframe{width:700px;height:480px;border:0}</style><iframe src="https://frame.mica.example/player"' + (url.pathname === '/embed' ? ' allow="fullscreen"' : '') + '></iframe>';
      return new Response(body, { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
    };
    globalThis.fullscreenFixture.respond = respond;
    await ses.protocol.handle('https', respond);
    app.on('session-created', ses => { void ses.protocol.handle('https', respond); });
    const win = BrowserWindow.getAllWindows()[0]; win.setBounds({ x: 0, y: 0, width: 1080, height: 820 });
    win.webContents.setBackgroundThrottling(false);
  }, { player });
  async function open(url) {
    await invoke('navigate', { input: url });
    await until(() => app.evaluate(({ webContents }, url) => webContents.getAllWebContents().some(wc => wc.getURL() === url && !wc.isLoading()), url), 'Local fullscreen fixture did not load');
    await app.evaluate((_, url) => { globalThis.fullscreenFixture.target = url; }, url);
    await until(() => app.evaluate(({ BrowserWindow, webContents }, url) => {
      const win = BrowserWindow.getAllWindows()[0], wc = webContents.getAllWebContents().find(wc => wc.getURL() === url);
      return win.contentView.children.some(view => view.webContents === wc && view.getBounds().height > 200);
    }, url), 'Native player view was not attached');
  }
  const pageEval = (code, gesture = false) => app.evaluate(({ webContents }, options) => {
    const wc = webContents.getAllWebContents().find(wc => wc.getURL() === globalThis.fullscreenFixture.target);
    return wc.executeJavaScript(options.code, options.gesture);
  }, { code, gesture });
  const metrics = () => app.evaluate(({ BrowserWindow, webContents }) => {
    const win = BrowserWindow.getAllWindows()[0];
    const wc = webContents.getAllWebContents().find(wc => wc.getURL() === globalThis.fullscreenFixture.target);
    const view = win.contentView.children.find(view => view.webContents === wc);
    return { fullscreen: win.isFullScreen(), maximized: win.isMaximized(), content: win.getContentBounds(), view: view?.getBounds() };
  });
  const frameEval = code => app.evaluate(async ({ webContents }, code) => {
    const wc = webContents.getAllWebContents().find(wc => wc.getURL() === globalThis.fullscreenFixture.target);
    const frame = wc.mainFrame.framesInSubtree.find(frame => frame.url === 'https://frame.mica.example/player');
    if (!frame) throw new Error('Missing embedded player fixture');
    return frame.executeJavaScript(code, true);
  }, code);
  async function enter(embedded = false) {
    if (embedded) await frameEval("document.querySelector('#fullscreen').click()");
    else await pageEval("document.querySelector('#fullscreen').click()", true);
    await until(async () => (await metrics()).fullscreen && await pageEval('!!document.fullscreenElement'), 'Player did not enter native and HTML fullscreen');
    await until(async () => {
      const m = await metrics(); return m.view?.x === 0 && m.view?.y === 0 && m.view.width === m.content.width && m.view.height === m.content.height;
    }, 'Fullscreen page does not cover the native content area');
  }
  async function escape(keepNative = false) {
    await app.evaluate(({ webContents }) => {
      const wc = webContents.getAllWebContents().find(wc => wc.getURL() === globalThis.fullscreenFixture.target);
      wc.sendInputEvent({ type: 'keyDown', keyCode: 'Escape' }); wc.sendInputEvent({ type: 'keyUp', keyCode: 'Escape' });
    });
    await until(async () => (await metrics()).fullscreen === keepNative && !await pageEval('!!document.fullscreenElement'), 'Escape did not restore fullscreen ownership');
    await until(async () => (await metrics()).view?.y > 0, 'Browser toolbar bounds did not return after fullscreen');
  }
  await open(origin + '/player');
  if (expectDenied) {
    await pageEval("document.querySelector('#fullscreen').click()", true);
    await pause(1000);
    const native = await metrics(), html = await pageEval('({fullscreen:!!document.fullscreenElement,error:window.fixtureError,enabled:document.fullscreenEnabled})');
    console.log('MICA_FULLSCREEN_BASELINE ' + JSON.stringify({ native, html }));
    const coversWindow = native.view?.x === 0 && native.view?.y === 0 && native.view?.width === native.content.width && native.view?.height === native.content.height;
    assert.ok(!html.fullscreen || !native.fullscreen || !coversWindow, 'The baseline unexpectedly supports a complete fullscreen transition');
    return { reproduced: true, native, html };
  }
  assert.equal(await pageEval('navigator.userActivation.isActive'), false);
  const noGesture = await pageEval("document.querySelector('#player').requestFullscreen().then(()=>'entered',error=>error.name)");
  assert.notEqual(noGesture, 'entered', 'Fullscreen was granted without a user gesture');
  assert.equal((await metrics()).fullscreen, false);
  await enter();
  const image = await app.evaluate(async ({ webContents }) => {
    const wc = webContents.getAllWebContents().find(wc => wc.getURL() === globalThis.fullscreenFixture.target);
    const image = await wc.capturePage(), bitmap = image.getBitmap(), size = image.getSize();
    let colored = 0;
    for (let i = 0; i < bitmap.length; i += 4) if (Math.max(bitmap[i], bitmap[i+1], bitmap[i+2]) - Math.min(bitmap[i], bitmap[i+1], bitmap[i+2]) > 50) colored++;
    return { png: image.toPNG().toString('base64'), colored, pixels: size.width * size.height };
  });
  assert.ok(image.colored > image.pixels / 2, 'Fullscreen video canvas is blank or obscured');
  fs.writeFileSync(path.join(output, 'fullscreen-player.png'), Buffer.from(image.png, 'base64'));
  await escape();
  await enter(); await pageEval('document.exitFullscreen()');
  await until(async () => !(await metrics()).fullscreen && (await metrics()).view?.y > 0, 'Player exit did not restore the browser');
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setFullScreen(true));
  await until(async () => (await metrics()).fullscreen, 'Native fullscreen fixture did not start');
  await enter(); await escape(true);
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setFullScreen(false));
  await until(async () => !(await metrics()).fullscreen && (await metrics()).view?.y > 0, 'Native fullscreen fixture did not restore');
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].maximize());
  await until(async () => (await metrics()).maximized, 'Maximized fixture did not start');
  await enter(); await escape();
  assert.equal((await metrics()).maximized, true, 'Exiting the player lost the maximized window mode');
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].unmaximize());
  await until(async () => !(await metrics()).maximized, 'Maximized fixture did not restore');
  await open(origin + '/embed-denied');
  await until(() => frameEval('document.readyState === "complete"'), 'Non-delegated frame did not load');
  assert.equal(await frameEval('document.fullscreenEnabled'), false);
  assert.notEqual(await frameEval("document.querySelector('#player').requestFullscreen().then(()=>'entered',error=>error.name)"), 'entered');
  assert.equal((await metrics()).fullscreen, false);
  await open(origin + '/embed'); await enter(true); await escape();
  const first = (await snapshot()).activeId;
  await open(origin + '/player'); await enter();
  await invoke('newTab', { isPrivate: false });
  await until(() => app.evaluate(({ BrowserWindow }) => !BrowserWindow.getAllWindows()[0].isFullScreen()), 'Opening a tab left native fullscreen behind');
  await invoke('switchTab', { id: first });
  await until(async () => (await metrics()).view?.y > 0 && !await pageEval('!!document.fullscreenElement'), 'Switching back kept stale fullscreen state');
  await enter(); await open(origin + '/next');
  assert.equal((await metrics()).fullscreen, false);
  await enter();
  await invoke('closeTab', { id: first });
  await until(() => app.evaluate(({ BrowserWindow }) => !BrowserWindow.getAllWindows()[0].isFullScreen()), 'Closing the player left fullscreen behind');
  await invoke('newTab', { isPrivate: true });
  await open(origin + '/private-player'); await enter(); await escape();
  await invoke('closePrivateTabs');
  assert.equal(await app.evaluate(() => globalThis.fullscreenFixture.external), 0);
  return { player: true, embedded: true, escape: true, playerExit: true, switchTab: true, navigation: true,
    closeTab: true, privatePlayer: true, noGestureDenied: true, undelegatedFrameDenied: true,
    priorFullscreenPreserved: true, maximizedPreserved: true, nonblankPixels: true };
}

(async () => {
  let app;
  try {
    app = await _electron.launch({ ...(executable ? { executablePath: path.resolve(executable) } : {}), env,
      args: [...(executable ? [] : [root]), '--user-data-dir=' + profile, '--disable-features=CalculateNativeWinOcclusion',
        '--disable-backgrounding-occluded-windows', '--disable-renderer-backgrounding', '--disable-background-timer-throttling'] });
    const version = await app.evaluate(({ app }) => app.getVersion());
    assert.equal(version, require('../package.json').version);
    const result = await check(app);
    const asar = executable && path.join(path.dirname(path.resolve(executable)), 'resources/app.asar');
    fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify({ version,
      executable: executable ? path.resolve(executable) : 'source',
      asarSha256: asar ? crypto.createHash('sha256').update(fs.readFileSync(asar)).digest('hex') : null,
      ...result, syntheticSilentVideo: true, externalNetwork: false, globalInput: false }, null, 2));
    if (!expectDenied) console.log('MICA_FULLSCREEN_UI_OK player=true iframe=true escape=true restore=true nonblank=true externalNetwork=false');
  } finally {
    if (app) await app.close();
    assert.equal(path.dirname(profile), os.tmpdir());
    assert.equal(fs.realpathSync(profile).toLowerCase(), profile.toLowerCase());
    assert.ok(path.basename(profile).startsWith('mica-fullscreen-ui-'));
    fs.rmSync(profile, { recursive: true, force: true, maxRetries: 5, retryDelay: 200 });
  }
})().catch(error => { console.error(error.stack || error.message); process.exitCode = 1; });
