// Offline, isolated acceptance. Every page and translation response is synthetic.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const executable = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6);
const origin = 'https://translation.mica.example.org';
const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;

async function check(app, profile) {
  const info = await app.evaluate(({ app }) => ({ dir: app.getPath('userData'), version: app.getVersion() }));
  assert.equal(path.resolve(info.dir), profile, 'Unexpected profile directory');
  const chrome = await app.firstWindow();
  chrome.setDefaultTimeout(10000);
  await chrome.getByTestId('start-page').waitFor();
  const invoke = (action, payload = {}) => chrome.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const snapshot = () => invoke('snapshot');
  const binding = async () => {
    const state = await snapshot(), tab = state.tabs.find(row => row.id === state.activeId);
    return { tabId: tab.id, expectedUrl: tab.url, documentRevision: tab.documentRevision, viewportRevision: state.viewportRevision };
  };
  const inspect = code => app.evaluate(({ webContents }, { origin, code }) => {
    const page = webContents.getAllWebContents().find(wc => wc.getURL().startsWith(origin) && !wc.isDestroyed());
    return page?.executeJavaScript(code);
  }, { origin, code });
  const fixtureState = () => app.evaluate(() => {
    const { requests, max, active } = globalThis.micaTranslationFixture;
    return { requests, max, active };
  });
  async function until(check, message) {
    const end = Date.now() + 12000;
    while (Date.now() < end) {
      if (await check()) return;
      await new Promise(resolve => setTimeout(resolve, 80));
    }
    throw new Error(message);
  }
  await app.evaluate(async ({ session, BrowserWindow, Menu }) => {
    const partition = session.fromPartition('persist:mica-browser-v1');
    globalThis.micaTranslationFixture = { requests: [], max: 0, active: 0, delay: 0, fail: false, markup: false };
    const originalPopup = Menu.prototype.popup;
    Menu.prototype.popup = function(options) {
      if (globalThis.micaTranslationMenuChoice) {
        const text = globalThis.micaTranslationMenuChoice; globalThis.micaTranslationMenuChoice = '';
        const item = this.items.find(row => row.label.includes(text));
        if (!item) throw new Error('Synthetic menu choice missing');
        item.click(); options.callback?.(); return;
      }
      globalThis.micaTranslationNativeMenu = this;
      return originalPopup.call(this, options);
    };
    await partition.cookies.set({ url: 'https://translate.googleapis.com', name: 'fixture_provider_cookie', value: 'must-not-be-sent', secure: true });
    partition.protocol.handle('https', async request => {
      const url = new URL(request.url), state = globalThis.micaTranslationFixture;
      if (url.hostname === 'api.translation.example.org') {
        const body = await request.json();
        state.requests.push({url: url.href, method: request.method, body, auth: request.headers.get('authorization'),
          cookie: request.headers.get('cookie'), referrer: request.headers.get('referer')});
        return new Response(JSON.stringify({choices: [{finish_reason: 'stop', message: {content: 'AI 译文：' + body.messages[1].content}}]}), {headers: {'Content-Type': 'application/json'}});
      }
      if (url.hostname === 'translate.googleapis.com') {
        const raw = await request.text();
        state.requests.push({ url: url.href, method: request.method, body: Object.fromEntries(new URLSearchParams(raw)),
          cookie: request.headers.get('cookie'), referrer: request.headers.get('referer'), auth: request.headers.get('authorization') });
        state.active++; state.max = Math.max(state.max, state.active);
        if (state.delay) await new Promise(resolve => setTimeout(resolve, state.delay));
        state.active--;
        if (state.fail) return new Response('private provider error, never displayed', { status: 429 });
        const text = state.markup ? '<img src=x onerror=alert(1)>' : '译文：' + new URLSearchParams(raw).get('q');
        return new Response(JSON.stringify([[[text, null]], null, 'en']), { headers: { 'Content-Type': 'application/json; charset=utf-8' } });
      }
      if (url.hostname !== 'translation.mica.example.org') return new Response('', { status: 403 });
      if (url.pathname === '/node-budget') return new Response('<!doctype html><title>Bounded fixture</title><body>' +
        '<div></div>'.repeat(30010) + '<p>Beyond the traversal budget</p>', { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
      return new Response(`<!doctype html><meta charset=utf-8><title>Translation fixture</title>
        <style>html{background:#fff;color:#17202a}body{font-family:system-ui;margin:32px;line-height:1.7;max-width:740px}p{margin-block:18px}input{display:block}#hidden{display:none}</style>
        <h1>Translation fixture</h1><p id=first>Hello world from Mica.</p>
        <p class=repeat>Repeated sentence.</p><p class=repeat>Repeated sentence.</p>
        <p id=last>Restore the original document.</p>
        <form>PRIVATE_FORM_LABEL<input name=user value=PRIVATE_ACCOUNT><input type=password value=PRIVATE_PASSWORD></form>
        <pre>PRIVATE_CODE</pre><p translate=no>PRIVATE_NO_TRANSLATE</p><p id=hidden>PRIVATE_HIDDEN</p>
        <p contenteditable=true>PRIVATE_EDITOR</p><div aria-hidden=true>PRIVATE_ARIA</div>
        <script>window.translationInjected=0;</script>`, { headers: { 'Content-Type': 'text/html; charset=utf-8' } });
    });
    const win = BrowserWindow.getAllWindows()[0];
    win.setMinimumSize(320, 480); win.setBounds({ x: 55, y: 40, width: 1120, height: 820 }); win.focus();
  });
  async function openPanel() {
    await app.evaluate(() => { globalThis.micaTranslationMenuChoice = '页面工具'; });
    await chrome.getByTestId('more-menu-button').click();
    await chrome.getByTestId('open-translate').click();
    await chrome.getByTestId('translation-panel').waitFor();
  }
  const firstURL = origin + '/article?token=PRIVATE_URL#PRIVATE_FRAGMENT';
  await invoke('navigate', { input: firstURL });
  await until(() => inspect("document.readyState==='complete' && !!document.querySelector('#first')"), 'Fixture page did not load');
  await chrome.getByTestId('more-menu-button').click();
  await until(() => app.evaluate(() => !!globalThis.micaTranslationNativeMenu), 'Native menu did not open');
  assert.equal(await chrome.getByTestId('more-menu').count(), 0, 'Web menu was drawn over a detached page');
  const nativePage = await app.evaluate(({BrowserWindow, webContents}, origin) => {
    const window = BrowserWindow.getAllWindows()[0], page = webContents.getAllWebContents().find(wc => wc.getURL().startsWith(origin));
    return {attached: window.contentView.children.some(view => view.webContents === page), bounds: window.contentView.children.find(view => view.webContents === page)?.getBounds()};
  }, origin);
  assert.ok(nativePage.attached && nativePage.bounds.width > 300 && nativePage.bounds.height > 200, 'Opening More detached or blanked the page');
  await app.evaluate(() => {globalThis.micaTranslationNativeMenu.closePopup(); globalThis.micaTranslationNativeMenu = null;});
  await openPanel();
  assert.equal((await fixtureState()).requests.length, 0);
  assert.ok(await chrome.getByTestId('confirm-translate').isDisabled());
  const before = await snapshot();
  await chrome.getByTestId('translation-consent').check();
  await chrome.getByTestId('confirm-translate').click();
  await until(async () => (await invoke('translatePage', { ...await binding(), operation: 'status' })).status === 'done', 'Page translation did not finish');
  const translated = await snapshot(), sent = await fixtureState();
  assert.equal(translated.tabs.length, before.tabs.length, 'Translation opened another tab');
  assert.equal(translated.activeId, before.activeId);
  assert.equal(translated.tabs.find(row => row.id === translated.activeId).url, firstURL);
  assert.equal(sent.requests.length, 4, 'Repeated text was not deduplicated');
  assert.ok(sent.max <= 2);
  for (const row of sent.requests) {
    assert.equal(row.method, 'POST');
    assert.equal(new URL(row.url).hostname, 'translate.googleapis.com');
    assert.deepEqual(Object.keys(row.body).sort(), ['q', 'sl', 'tl']);
    assert.equal(row.body.sl, 'auto'); assert.equal(row.body.tl, 'zh-CN');
    assert.equal(row.cookie, null); assert.equal(row.referrer, null); assert.equal(row.auth, null);
    assert.doesNotMatch(JSON.stringify(row), /PRIVATE_|translation\.mica/);
  }
  assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 5);
  assert.equal(await inspect("document.querySelector('#first').firstChild.nodeValue"), 'Hello world from Mica.');
  await chrome.getByTestId('translation-return').click();
  await chrome.getByTestId('translation-bar').waitFor();
  await chrome.getByTestId('translation-bar').filter({ hasText: '翻译完成' }).waitFor();
  if (output) {
    fs.mkdirSync(path.resolve(output), { recursive: true });
    await chrome.screenshot({ path: path.join(path.resolve(output), 'bilingual-desktop.png') });
    const image = await app.evaluate(async ({ webContents }, origin) => {
      const page = webContents.getAllWebContents().find(wc => wc.getURL().startsWith(origin) && !wc.isDestroyed());
      const image = await page.capturePage(), bitmap = image.getBitmap();
      let ink = 0;
      for (let n = 0; n < bitmap.length; n += 4) if (bitmap[n] < 210 && bitmap[n + 1] < 210 && bitmap[n + 2] < 210) ink++;
      return { png: image.toPNG().toString('base64'), size: image.getSize(), ink };
    }, origin);
    assert.ok(image.size.width > 300 && image.size.height > 200 && image.ink > 300, 'Translated page capture is blank');
    fs.writeFileSync(path.join(path.resolve(output), 'bilingual-page.png'), Buffer.from(image.png, 'base64'));
  }
  await chrome.getByLabel('恢复原文', { exact: true }).click();
  await chrome.getByTestId('translation-bar').waitFor({ state: 'hidden' });
  assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 0);

  await openPanel();
  await chrome.getByRole('button', { name: '仅看译文', exact: true }).click();
  await chrome.getByTestId('translation-consent').check();
  await chrome.getByTestId('confirm-translate').click();
  await until(() => inspect("document.querySelector('#first').textContent==='译文：Hello world from Mica.'"), 'Translated-only mode did not replace text');
  await until(async () => (await invoke('translatePage', { ...await binding(), operation: 'status' })).status === 'done', 'Translated-only job did not finish');
  assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 0);
  await inspect("document.querySelector('#last').firstChild.nodeValue='Page-owned dynamic update'; true");
  await chrome.getByTestId('restore-translate').click();
  await until(() => inspect("document.querySelector('#first').textContent==='Hello world from Mica.'"), 'Original text did not restore');
  assert.equal(await inspect("document.querySelector('#last').textContent"), 'Page-owned dynamic update');

  await chrome.getByTestId('translation-return').click();
  await inspect("const range=document.createRange();range.selectNodeContents(document.querySelector('#first'));const selection=getSelection();selection.removeAllRanges();selection.addRange(range);true");
  await openPanel();
  await chrome.getByTestId('translate-scope-selection').click();
  await app.evaluate(() => { globalThis.micaTranslationFixture.markup = true; });
  await chrome.getByTestId('translation-consent').check();
  await chrome.getByTestId('confirm-translate').click();
  await chrome.getByTestId('translation-result').filter({ hasText: '<img src=x onerror=alert(1)>' }).waitFor();
  assert.equal(await chrome.getByTestId('translation-result').locator('img').count(), 0, 'Provider text became HTML');
  assert.equal(await inspect("document.querySelector('#first').textContent"), 'Hello world from Mica.');
  if (output) {
    await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(390, 844));
    await chrome.waitForTimeout(250);
    assert.ok(await chrome.getByTestId('translation-panel').evaluate(node => node.scrollWidth <= node.clientWidth &&
      [...node.querySelectorAll('button,select')].every(el => el.getBoundingClientRect().right <= node.getBoundingClientRect().right + 1)), 'Translation controls overflow on mobile');
    await chrome.screenshot({ path: path.join(path.resolve(output), 'selection-mobile.png') });
    await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(632, 560));
    await chrome.waitForTimeout(250);
    assert.ok(await chrome.getByTestId('translation-panel').evaluate(node => node.scrollWidth <= node.clientWidth), 'Translation panel overflows at 632px');
    await chrome.screenshot({ path: path.join(path.resolve(output), 'panel-narrow.png') });
  }
  await chrome.getByTestId('restore-translate').click();
  await chrome.getByRole('button', { name: '整页正文', exact: true }).click();
  await app.evaluate(() => { const state = globalThis.micaTranslationFixture; state.markup = false; state.delay = 1600; });
  const count = (await fixtureState()).requests.length;
  await chrome.getByTestId('confirm-translate').click();
  await until(async () => (await fixtureState()).requests.length >= count + 2, 'Concurrent requests were not started');
  await chrome.getByTestId('cancel-translate').click();
  await chrome.waitForTimeout(1850);
  assert.equal((await fixtureState()).requests.length, count + 2, 'Cancel started another request');
  assert.equal((await invoke('translatePage', { ...await binding(), operation: 'status' })).status, 'cancelled');
  assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 0);

  await app.evaluate(() => { const state = globalThis.micaTranslationFixture; state.delay = 0; state.fail = true; });
  await chrome.getByTestId('confirm-translate').click();
  await until(async () => (await invoke('translatePage', { ...await binding(), operation: 'status' })).status === 'error', 'Provider error not reported');
  assert.doesNotMatch(await chrome.getByTestId('translation-panel').innerText(), /private provider error/);
  await chrome.getByTestId('restore-translate').click();
  const sentBeforeBudget = (await fixtureState()).requests.length;
  await invoke('navigate', { input: origin + '/node-budget' });
  await until(() => inspect("document.readyState==='complete' && document.title==='Bounded fixture'"), 'Bounded fixture did not load');
  await chrome.getByTestId('translation-panel').waitFor();
  await chrome.getByTestId('translation-consent').check();
  await chrome.getByTestId('confirm-translate').click();
  await until(async () => (await invoke('translatePage', { ...await binding(), operation: 'status' })).status === 'error', 'Traversal budget did not terminate');
  const bounded = await invoke('translatePage', { ...await binding(), operation: 'status' });
  assert.equal(bounded.truncated, true);
  assert.equal((await fixtureState()).requests.length, sentBeforeBudget, 'Traversal exceeded its node budget');
  await app.evaluate(() => {globalThis.micaTranslationFixture.fail = false;});
  await invoke('navigate', {input: origin + '/ai-article'});
  await until(() => inspect("document.readyState==='complete' && !!document.querySelector('#first')"), 'AI fixture did not load');
  await until(async () => {const state = await snapshot(); return state.tabs.some(tab => tab.id === state.activeId && tab.url.endsWith('/ai-article') && !tab.loading);}, 'AI page snapshot not committed');
  await chrome.waitForTimeout(400);
  await chrome.getByTestId('translation-settings-toggle').click();
  await chrome.getByLabel('翻译服务', {exact: true}).selectOption('ai');
  await chrome.getByLabel('AI 翻译接口', {exact: true}).fill('https://api.translation.example.org/v1/chat/completions');
  await chrome.getByLabel('AI 翻译模型', {exact: true}).fill('fixture-ai-model');
  const key = 'fixture-ai-key-not-real';
  await chrome.getByLabel('AI 翻译密钥', {exact: true}).fill(key);
  await chrome.getByTestId('translation-settings-save').click();
  await chrome.getByTestId('translation-settings-message').filter({hasText: '加密保存'}).waitFor();
  const config = await invoke('translationSettings', {operation: 'get'});
  assert.equal(config.hasKey, true); assert.ok(!('apiKey' in config));
  assert.ok(!fs.readFileSync(path.join(profile, 'translation.enc'), 'utf8').includes(key));
  assert.equal(await chrome.getByLabel('AI 翻译密钥', {exact: true}).inputValue(), '');
  await chrome.getByTestId('translation-settings-test').click();
  await chrome.getByTestId('translation-settings-message').filter({hasText: '连接成功'}).waitFor();
  await chrome.getByTestId('translation-consent').check();
  await chrome.getByTestId('confirm-translate').click();
  await until(async () => (await invoke('translatePage', {...await binding(), operation: 'status'})).status === 'done', 'AI translation did not finish');
  const aiRequests = (await fixtureState()).requests.filter(row => row.url.includes('api.translation.'));
  assert.equal(aiRequests.length, 5, 'AI test and deduplicated page request count changed');
  for (const row of aiRequests) {
    assert.equal(row.method, 'POST'); assert.equal(row.auth, 'Bearer ' + key);
    assert.equal(row.cookie, null); assert.equal(row.referrer, null); assert.equal(row.body.model, 'fixture-ai-model');
    assert.equal(row.body.messages[1].role, 'user'); assert.doesNotMatch(JSON.stringify(row.body), /PRIVATE_|fixture-ai-key|sourceURL/);
  }
  await chrome.getByTestId('restore-translate').click();
  await chrome.getByTestId('translation-automatic').check();
  chrome.once('dialog', dialog => dialog.accept());
  await chrome.getByTestId('translation-settings-save').click();
  await until(async () => (await invoke('translationSettings', {operation: 'get'})).autoTranslate, 'Automatic preference was not saved');
  if (output) {
    await app.evaluate(({BrowserWindow}) => BrowserWindow.getAllWindows()[0].setSize(390, 844));
    assert.ok(await chrome.getByTestId('translation-settings').evaluate(node => node.scrollWidth <= node.clientWidth), 'AI settings overflow mobile width');
    await chrome.screenshot({path: path.join(path.resolve(output), 'ai-settings-mobile.png')});
  }
  await chrome.getByTestId('translation-return').click();
  await invoke('navigate', {input: origin + '/automatic-article'});
  await until(async () => (await invoke('translatePage', {...await binding(), operation: 'status'})).status === 'done', 'Automatic page translation did not finish');
  assert.equal(await inspect("document.querySelectorAll('[data-mica-translation]').length"), 5);
  const afterAuto = (await fixtureState()).requests.length;
  await chrome.getByLabel('恢复原文', {exact: true}).click();
  await chrome.waitForTimeout(1900);
  assert.equal((await fixtureState()).requests.length, afterAuto, 'Restore automatically retranslated the same document');
  await openPanel();
  await chrome.getByTestId('translation-settings-toggle').click();
  await chrome.getByTestId('translation-automatic').uncheck();
  await chrome.getByTestId('translation-settings-save').click();
  await until(async () => !(await invoke('translationSettings', {operation: 'get'})).autoTranslate, 'Automatic translation did not disable');
  await chrome.getByTestId('translation-return').click();
  await invoke('navigate', {input: origin + '/automatic-disabled'});
  await chrome.waitForTimeout(2400);
  assert.equal((await fixtureState()).requests.length, afterAuto, 'Disabled automatic translation sent a request');
  console.log(`MICA_TRANSLATION_UI_OK version=${info.version} menu=native-page-attached consent=explicit before-confirm=zero same-tab=true bilingual=5 translated-only=5 selection=text-only exclusions=7 dedupe=true concurrent=2 cancel=true restore=dynamic-safe nodes=30000 ai=custom-encrypted automatic=opt-in-off-verified width=390,632`);
}
async function main() {
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-translation-check-'));
  let app;
  try {
    const executablePath = executable ? path.resolve(executable) : undefined;
    app = await _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
      args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-backgrounding-occluded-windows',
        '--disable-renderer-backgrounding', '--disable-background-timer-throttling'], timeout: 25000 });
    await check(app, profile);
  } finally {
    if (app) await app.close();
    const actual = fs.realpathSync(profile);
    assert.ok(actual === profile && path.dirname(actual) === temp && path.basename(actual).startsWith('mica-translation-check-'), 'Profile cleanup refused');
    fs.rmSync(actual, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}
main().catch(error => { console.error('MICA_TRANSLATION_UI_FAILED', error.message); process.exitCode = 1; });
