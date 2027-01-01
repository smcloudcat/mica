const test = require('node:test');
const assert = require('node:assert/strict');
const { PageFullscreen } = require('../desktop/fullscreen.cjs');
const { SiteControls } = require('../desktop/sites.cjs');

function fixture() {
  const url = 'https://video.example/watch?fixture#player';
  const origin = new URL(url).origin;
  const f = { changes: 0, running: true, scripts: [] };
  const session = f.session = {
    setPermissionCheckHandler(fn) { this.check = fn; },
    setPermissionRequestHandler(fn) { this.request = fn; },
  };
  const frame = { url, origin, detached: false };
  const embedded = { url: 'https://player.example/embed', origin: 'https://player.example', detached: false };
  frame.framesInSubtree = [frame, embedded];
  const wc = f.wc = { mainFrame: frame, session, isDestroyed: () => !!wc.destroyed, getURL: () => wc.url,
    url, focus() {}, executeJavaScriptInIsolatedWorld(world, scripts) { f.scripts.push({ world, scripts }); return Promise.resolve(); } };
  const view = f.view = { webContents: wc };
  const tab = f.tab = { url, visible: true, view };
  const owner = f.owner = { full: false, calls: [], content: { x: 10, y: 20, width: 1920, height: 1080 },
    isDestroyed: () => !!owner.destroyed, isMinimized: () => !!owner.minimized, isVisible: () => !owner.hidden,
    isFullScreen: () => owner.full, getContentBounds: () => owner.content,
    setFullScreen(flag) { owner.full = flag; owner.calls.push(flag); } };
  f.active = tab;
  f.fullscreen = new PageFullscreen({ activeTab: () => f.active, getWindow: () => f.owner,
    running: () => f.running, changed: () => f.changes++ });
  f.details = { isMainFrame: true, requestingUrl: url };
  f.allowed = (details = f.details, originArg = origin) => f.fullscreen.permit(wc, details, originArg, session);
  return f;
}

test('fullscreen permits only a live visible page and its native frames without a persistent grant', () => {
  const f = fixture();
  assert.equal(f.allowed(), true);
  assert.equal(f.fullscreen.permit(f.wc, f.details, undefined, f.session), true);
  f.tab.isPrivate = true;
  assert.equal(f.allowed(), true);
  const embedded = f.wc.mainFrame.framesInSubtree[1];
  const details = { isMainFrame: false, requestingUrl: embedded.url };
  assert.equal(f.allowed(details, embedded.origin), true);
  assert.equal(f.allowed(details, 'https://other.example'), false);
  assert.equal(f.allowed({ ...details, isMainFrame: true }, embedded.origin), false);
  embedded.detached = true;
  assert.equal(f.allowed(details, embedded.origin), false);
  assert.deepEqual(f.owner.calls, []);
  assert.equal(f.fullscreen.current, null);
});

test('fullscreen rejects hidden, stale, foreign-session and untrusted documents before changing the window', () => {
  for (const change of [
    f => { f.active = {}; }, f => { f.running = false; }, f => { f.tab.visible = false; },
    f => { f.tab.error = 'failed'; }, f => { f.wc.destroyed = true; }, f => { f.owner.destroyed = true; },
    f => { f.owner.minimized = true; }, f => { f.owner.hidden = true; }, f => { f.owner.webContents = f.wc; },
    f => { f.tab.url = 'https://other.example/'; }, f => { f.tab.view = {}; }, f => { f.wc.session = {}; },
    f => { f.wc.mainFrame.detached = true; }, f => { f.wc.mainFrame.origin = 'null'; },
    f => { f.wc.getURL = () => { throw new Error('native view gone'); }; },
  ]) {
    const f = fixture(); change(f);
    assert.equal(f.allowed(), false);
    assert.deepEqual(f.owner.calls, []);
  }
  const f = fixture();
  for (const details of [undefined, {}, { ...f.details, isMainFrame: undefined }, { ...f.details, isMainFrame: false },
    { ...f.details, requestingUrl: 'https://other.example/' }, { ...f.details, requestingUrl: 'file:///private.html' },
    { ...f.details, requestingUrl: 'about:blank' }, { ...f.details, requestingUrl: 'https://user@video.example/' }])
    assert.equal(f.fullscreen.permit(f.wc, details, new URL(f.tab.url).origin, f.session), false);
});

test('site permission handlers route interactive fullscreen separately and still deny automatic fullscreen and capture', () => {
  const f = fixture();
  const sites = new SiteControls({ activeTab: () => f.active, getWindow: () => f.owner, getRevision: () => 0,
    changed() {}, dialog: {}, fullscreen: (wc, details, origin) => f.fullscreen.permit(wc, details, origin, f.session) });
  sites.configure(f.session);
  assert.equal(f.session.check(f.wc, 'fullscreen', new URL(f.tab.url).origin, f.details), true);
  let response;
  f.session.request(f.wc, 'fullscreen', allowed => { response = allowed; }, f.details);
  assert.equal(response, true);
  for (const permission of ['automatic-fullscreen', 'display-capture', 'media', 'keyboardLock', 'pointerLock', 'unknown']) {
    assert.equal(f.session.check(f.wc, permission, new URL(f.tab.url).origin, f.details), false);
    f.session.request(f.wc, permission, allowed => { response = allowed; }, f.details);
    assert.equal(response, false);
  }
});

test('HTML fullscreen covers content bounds, tracks resize and restores only the window mode it changed', () => {
  const f = fixture();
  f.fullscreen.enter(f.tab, f.view);
  assert.equal(f.owner.full, true);
  assert.deepEqual(f.fullscreen.bounds(f.tab), { x: 0, y: 0, width: 1920, height: 1080 });
  assert.deepEqual(f.owner.calls, [true]);
  f.owner.content = { width: 1280, height: 720 };
  assert.deepEqual(f.fullscreen.bounds(f.tab), { x: 0, y: 0, width: 1280, height: 720 });
  f.fullscreen.enter(f.tab, f.view);
  assert.deepEqual(f.owner.calls, [true]);
  assert.equal(f.fullscreen.leave(f.tab, f.view), true);
  assert.equal(f.owner.full, false);
  assert.equal(f.fullscreen.bounds(f.tab), null);
  assert.equal(f.scripts.length, 0, 'Native leave must not send a stale document exit');
  f.owner.full = true;
  f.fullscreen.enter(f.tab, f.view);
  f.fullscreen.leave(f.tab, f.view);
  assert.equal(f.owner.full, true, 'An existing F11 fullscreen window must remain fullscreen');
});

test('forced fullscreen exit clears native ownership even if the renderer is gone or refuses JavaScript', () => {
  for (const change of [
    () => {}, f => { f.wc.destroyed = true; },
    f => { f.wc.executeJavaScriptInIsolatedWorld = () => { throw new Error('gone'); }; },
  ]) {
    const f = fixture(); f.fullscreen.enter(f.tab, f.view); change(f);
    assert.equal(f.fullscreen.exit(f.tab), true);
    assert.equal(f.owner.full, false);
    assert.equal(f.fullscreen.current, null);
    assert.equal(f.fullscreen.exit(f.tab), false);
  }
  const f = fixture(); f.fullscreen.enter(f.tab, f.view); f.fullscreen.exit();
  assert.equal(f.scripts[0].world, 619);
  assert.match(f.scripts[0].scripts[0].code, /Document\.prototype\.exitFullscreen/);
});

test('stale fullscreen events cannot enter or leave a replacement tab or view', () => {
  const f = fixture();
  f.tab.visible = false;
  f.fullscreen.enter(f.tab, f.view);
  assert.deepEqual(f.owner.calls, []);
  assert.equal(f.fullscreen.current, null);
  f.tab.visible = true;
  f.fullscreen.enter(f.tab, f.view);
  assert.equal(f.fullscreen.leave({}, f.view), false);
  assert.equal(f.fullscreen.leave(f.tab, {}), false);
  assert.equal(f.fullscreen.exit({}), false);
  assert.equal(f.owner.full, true);
  f.tab.view = {};
  assert.equal(f.fullscreen.bounds(f.tab), null);
  assert.equal(f.fullscreen.exit(f.tab), true);
  assert.equal(f.owner.full, false);
});
