const test = require('node:test');
const assert = require('node:assert/strict');
const { SiteControls } = require('../desktop/sites.cjs');

const origin = 'https://call.mica.example:8443';
const url = `${origin}/room?private-query#fragment`;

// No Electron process, device, network or persistent profile is involved.
function fixture(pageUrl = url) {
  const f = { prompts: [], changes: 0, storage: [], response: () => ({ response: 0 }), current: true };
  const ses = f.ses = {
    setPermissionCheckHandler(fn) { this.check = fn; },
    setPermissionRequestHandler(fn) { this.request = fn; },
    async clearStorageData(options) { f.storage.push(options); },
  };
  f.newTab = (address = pageUrl) => {
    const webContents = {
      session: ses, url: address, mainFrame: { origin: new URL(address).origin },
      isDestroyed() { return !!this.closed; }, isLoadingMainFrame() { return !!this.loading; },
      getURL() { return this.url; },
    };
    return { url: address, view: { webContents }, visible: true, documentRevision: 1 };
  };
  f.owner = {
    isDestroyed() { return !!this.closed; }, isMinimized() { return !!this.minimized; },
    isVisible() { return !this.hidden; }, isFocused() { return !this.blurred; },
  };
  f.active = f.tab = f.newTab();
  f.wc = f.tab.view.webContents;
  const controls = f.controls = new SiteControls({
    getRevision: () => f.viewport ?? 0,
    activeTab: () => f.active, getWindow: () => f.owner, changed: () => f.changes++,
    dialog: { showMessageBox(owner, options) { f.prompts.push({ owner, ...options }); return f.response(); } },
  });
  controls.configure(ses);
  const details = { isMainFrame: true, requestingUrl: pageUrl, securityOrigin: new URL(pageUrl).origin };
  f.request = async (overrides = {}, permission = 'media', wc = f.wc) => {
    const responses = [];
    await ses.request(wc, permission, allowed => responses.push(allowed), { ...details, mediaTypes: ['audio'], ...overrides });
    assert.equal(responses.length, 1);
    return responses[0];
  };
  f.check = (overrides = {}, permission = 'media', wc = f.wc, from = details.securityOrigin) =>
    ses.check(wc, permission, from, { ...details, mediaType: 'video', ...overrides });
  f.clear = () => controls.clear(f.tab, ses, () => f.current);
  return f;
}

test('an old modal reply cannot grant access or clear after switching away and back', async () => {
  const f = fixture();
  f.response = () => { f.viewport = (f.viewport ?? 0) + 2; return { response: 1 }; };
  assert.equal(await f.request(),false);
  assert.equal(f.controls.status(f.tab),'ask');
  await assert.rejects(f.clear(),/网页已变化/);
  assert.deepEqual(f.storage,[]);
});

test('only explicit native consent grants both media devices for one HTTPS origin and session', async () => {
  const f = fixture();
  const { controls, tab } = f;
  assert.equal(controls.status(tab), 'ask');
  assert.equal(f.check(), false);
  for (const mode of ['allow', 'denied', true, ['block'], undefined]) assert.throws(() => controls.set(tab, mode));
  assert.equal(await f.request(), false);
  const prompt = f.prompts[0];
  assert.equal(prompt.owner, f.owner);
  assert.equal(prompt.defaultId, 0);
  assert.equal(prompt.cancelId, 0);
  assert.ok(prompt.message.includes(origin));
  assert.match(prompt.message, /摄像头和麦克风/);
  assert.match(prompt.detail, /当前请求：麦克风/);
  assert.match(prompt.detail, /关闭相关网页/);
  assert.doesNotMatch(prompt.message + prompt.detail, /private-query|fragment/);
  assert.equal(f.changes, 0);
  f.response = () => ({ response: 1 });
  assert.equal(await f.request(), true);
  assert.equal(controls.status(tab), 'allow');
  assert.equal(f.check(), true);
  assert.equal(await f.request({ mediaTypes: ['video'] }), true);
  assert.equal(f.prompts.length, 2);
  assert.equal(f.changes, 1);
  assert.equal(controls.status(f.newTab(`${origin}/other`)), 'allow');
  assert.equal(controls.status(f.newTab('https://call.mica.example/')), 'ask');
  assert.equal(controls.status(f.newTab('https://chat.mica.example:8443/')), 'ask');
  assert.throws(() => controls.configure({}), /会话/);
  const restart = fixture();
  assert.equal(restart.controls.status(restart.tab), 'ask');
  assert.equal(controls.set(tab, 'block'), null);
  assert.equal(controls.status(tab), 'block');
  assert.equal(f.check(), false);
  assert.equal(await f.request(), false);
  assert.equal(f.prompts.length, 2);
  assert.equal(controls.set(tab, 'ask'), null);
  assert.equal(controls.status(tab), 'ask');
  assert.equal(f.check(), false);
  assert.equal(f.changes, 3);
});

test('non-media, subframes, missing provenance and mismatched origins stay denied even after consent', async () => {
  const f = fixture();
  f.response = () => ({ response: 1 });
  assert.equal(await f.request(), true);
  for (const permission of ['geolocation', 'notifications', 'display-capture', 'clipboard-read', 'unknown']) {
    assert.equal(await f.request({}, permission), false);
    assert.equal(f.check({}, permission), false);
  }
  for (const permission of ['clipboard-write', 'clipboard-sanitized-write']) {
    assert.equal(await f.request({}, permission), true);
    assert.equal(f.check({}, permission), true);
  }
  for (const invalid of [
    { isMainFrame: false }, { isMainFrame: undefined }, { embeddingOrigin: origin },
    { securityOrigin: 'null' }, { securityOrigin: 'https://call.mica.example' },
    { requestingUrl: undefined }, { requestingUrl: 'https://other.mica.example/' },
    { requestingUrl: 'http://call.mica.example:8443/' }, { requestingUrl: `blob:${origin}/id` },
  ]) {
    assert.equal(await f.request(invalid), false);
    assert.equal(f.check(invalid), false);
  }
  assert.equal(f.check({}, 'media', f.wc, 'https://other.mica.example'), false);
  assert.equal(f.check({ mediaType: 'unknown' }), false);
  for (const mediaTypes of [[], ['screen'], ['video', 'invalid'], null]) assert.equal(await f.request({ mediaTypes }), false);
  for (const wc of [null, f.newTab().view.webContents]) {
    assert.equal(await f.request({}, 'media', wc), false);
    assert.equal(f.check({}, 'media', wc), false);
  }
  f.tab.visible = false;
  assert.equal(await f.request(), false);
  assert.equal(f.check(), false);
  f.tab.visible = true;
  for (const state of ['minimized', 'hidden', 'blurred']) {
    f.owner[state] = true;
    assert.equal(await f.request(), false);
    assert.equal(f.check(), false);
    f.owner[state] = false;
  }
  assert.equal(f.prompts.length, 1);
});

test('private, inactive, stale and non-web pages cannot alter site controls or clear data', async () => {
  for (const invalidate of [
    f => { f.tab.isPrivate = true; }, f => { f.active = f.newTab(); }, f => { f.tab.error = 'failed'; },
    f => { f.tab.url = 'https://other.example/'; }, f => { f.wc.loading = true; }, f => { f.wc.closed = true; },
    f => { f.wc.session = {}; }, f => { f.owner.closed = true; }, f => { f.owner.webContents = f.wc; },
    f => { f.wc.mainFrame.detached = true; }, f => { f.wc.mainFrame.origin = 'null'; },
    f => { f.wc.getURL = () => { throw new Error('view gone'); }; },
    f => { f.tab.view = null; },
  ]) {
    const f = fixture();
    invalidate(f);
    if (f.tab === f.active) assert.equal(f.controls.status(f.tab), 'denied');
    assert.equal(await f.request(), false);
    assert.throws(() => f.controls.set(f.tab, 'block'));
    await assert.rejects(f.clear());
    assert.equal(f.prompts.length, 0);
    assert.deepEqual(f.storage, []);
  }
  for (const address of ['mica://newtab', 'about:blank', 'file:///local.html', `blob:${origin}/id`, 'https://name@call.mica.example/']) {
    const f = fixture(address);
    assert.equal(f.controls.status(f.tab), 'denied');
    await assert.rejects(f.clear());
    assert.equal(f.prompts.length, 0);
  }
});

test('late native consent cannot apply to a replacement document, window or tab, or override a reset', async () => {
  for (const change of [
    f => { f.active = f.newTab(); }, f => { f.owner = { ...f.owner }; }, f => { f.tab.documentRevision++; },
    f => { f.wc.mainFrame = { ...f.wc.mainFrame }; }, f => { f.tab.view = f.newTab().view; },
    f => { f.wc.url = f.tab.url = `${origin}/other`; }, f => { f.wc.closed = true; },
    f => { f.owner.blurred = true; }, f => { f.tab.visible = false; },
    f => { f.controls.set(f.tab, 'ask'); }, f => { f.controls.set(f.tab, 'block'); f.controls.set(f.tab, 'ask'); },
  ]) {
    const f = fixture();
    const pending = Promise.withResolvers();
    f.response = () => pending.promise;
    const answer = f.request();
    assert.equal(await f.request(), false);
    await assert.rejects(f.clear(), /完成/);
    assert.equal(f.prompts.length, 1);
    change(f);
    pending.resolve({ response: 1 });
    assert.equal(await answer, false);
    assert.equal(f.controls.status(f.newTab()), 'ask');
  }
});

test('dialog failures and unexpected results deny once and release the prompt lock', async () => {
  const f = fixture();
  for (const respond of [() => { throw new Error('gone'); }, () => Promise.reject(new Error('gone')), () => ({ response: '1' })]) {
    f.response = respond;
    assert.equal(await f.request(), false);
    assert.equal(f.controls.status(f.tab), 'ask');
  }
  assert.equal(f.prompts.length, 3);
  assert.equal(f.changes, 0);
});

test('confirmed clearing targets only the exact origin and explicitly listed storage types; never cookies', async () => {
  for (const address of [url, 'http://call.mica.example:8080/room']) {
    const f = fixture(address);
    if (address === url) f.controls.set(f.tab, 'block');
    else {
      assert.equal(f.controls.status(f.tab), 'denied');
      assert.throws(() => f.controls.set(f.tab, 'ask'));
      assert.equal(await f.request(), false);
    }
    assert.equal(await f.clear(), false);
    assert.deepEqual(f.storage, []);
    const prompt = f.prompts[0];
    assert.equal(prompt.owner, f.owner);
    assert.equal(prompt.defaultId, 0);
    assert.equal(prompt.cancelId, 0);
    assert.ok(prompt.message.includes(new URL(address).origin));
    assert.doesNotMatch(prompt.message + prompt.detail, /private-query|fragment/);
    assert.match(prompt.detail, /不会删除 Cookie、HTTP 缓存/);
    f.response = () => ({ response: 1 });
    assert.equal(await f.clear(), true);
    assert.deepEqual(f.storage, [{ origin: new URL(address).origin,
      storages: ['localstorage', 'indexdb', 'filesystem', 'serviceworkers', 'cachestorage'] }]);
    assert.equal(f.controls.status(f.tab), address === url ? 'block' : 'denied');
  }
});

test('clearing rechecks the viewport, session and document after confirmation and before deleting anything', async () => {
  const f = fixture();
  await assert.rejects(f.controls.clear(f.tab, {}, () => true));
  await assert.rejects(f.controls.clear(f.tab, f.ses, () => false));
  assert.equal(f.prompts.length, 0);
  for (const invalidate of [
    f => { f.current = false; }, f => { f.active = f.newTab(); }, f => { f.tab.documentRevision++; },
    f => { f.wc.mainFrame = { ...f.wc.mainFrame }; }, f => { f.tab.isPrivate = true; },
    f => { f.wc.session = {}; }, f => { f.wc.loading = true; }, f => { f.owner.closed = true; },
  ]) {
    const current = fixture();
    const pending = Promise.withResolvers();
    current.response = () => pending.promise;
    const clear = current.clear();
    await assert.rejects(current.clear(), /完成/);
    assert.equal(await current.request(), false);
    invalidate(current);
    pending.resolve({ response: 1 });
    await assert.rejects(clear, /已变化/);
    assert.deepEqual(current.storage, []);
  }
});

test('storage failures propagate without broadening scope or leaving the prompt locked', async () => {
  const f = fixture();
  const calls = [];
  f.ses.clearStorageData = async options => { calls.push(options.origin); throw new Error('storage error'); };
  f.ses.clearData = f.ses.clearCache = f.ses.clearAuthCache = () => calls.push('all');
  f.response = () => ({ response: 1 });
  await assert.rejects(f.clear(), /storage error/);
  assert.deepEqual(calls, [origin]);
  f.response = () => ({ response: 0 });
  assert.equal(await f.clear(), false);
});
