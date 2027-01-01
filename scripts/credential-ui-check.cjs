// Offline acceptance for a source build or --exe=<unpacked Mica.exe>.
const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const os = require('node:os');
const path = require('node:path');
const crypto = require('node:crypto');
const { _electron } = require('playwright');

const root = path.resolve(__dirname, '..');
const executable = process.argv.slice(2).find(arg => arg.startsWith('--exe='))?.slice(6);
const output = path.resolve(process.argv.slice(2).find(arg => arg.startsWith('--out='))?.slice(6) || '.workbuddy/credential-loopback-proof');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Run through scripts/run-isolated-desktop.ps1; no GUI test was started on the daily desktop.');
const origin = 'https://accounts.mica.example';
const initialPassword = 'fixture-initial-11';
const secondPassword = 'fixture-second-22';
const updatedPassword = 'fixture-updated-33';
const env = { ...process.env };
delete env.ELECTRON_RUN_AS_NODE;
delete env.NODE_OPTIONS;

async function check(app, profile) {
  const appInfo = await app.evaluate(({ app }) => ({ dir: app.getPath('userData'), version: app.getVersion() }));
  assert.equal(path.resolve(appInfo.dir), profile, 'Unexpected profile directory');
  const chrome = await app.firstWindow();
  const id = name => chrome.getByTestId('credential-' + name);
  const shown = (name, text) => id(name).filter({ hasText: text }).waitFor();
  const invoke = (action, payload = {}) => chrome.evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  chrome.setDefaultTimeout(8000);
  await chrome.getByTestId('start-page').waitFor();
  await app.evaluate(async ({ session, BrowserWindow, ipcMain, app }) => {
    globalThis.micaCredentialDiagnostics = {monitor: 0, submitted: 0, preloadErrors: 0};
    ipcMain.on('mica:credential-monitor', () => {globalThis.micaCredentialDiagnostics.monitor++;});
    ipcMain.on('mica:credential-submitted', () => {globalThis.micaCredentialDiagnostics.submitted++;});
    app.on('web-contents-created', (_event, contents) => contents.on('preload-error', () => {globalThis.micaCredentialDiagnostics.preloadErrors++;}));
    const partition = session.fromPartition('persist:mica-browser-v1');
    function fixture(request) {
      const url = new URL(request.url);
      if (!['accounts.mica.example', 'other.mica.example', 'localhost', '127.0.0.1', '[::1]', 'localhost.evil.example'].includes(url.hostname)) return new Response('', { status: 403 });
      const register = url.pathname.startsWith('/register');
      if (url.pathname === '/success') return new Response('<!doctype html><title>Completed fixture</title><h1>Account session</h1>', {headers: {'Content-Type': 'text/html'}});
      const action = url.pathname === '/cross-site' ? 'https://other.mica.example/submit' : '/submit';
      return new Response(`<!doctype html><meta charset=utf-8><title>Mica credential fixture</title>
        <form action="${action}" method="post"><input name=account autocomplete=username>
        <input name=pass type=password autocomplete=${register ? 'new-password' : 'current-password'}>
        ${register ? '<input name=confirm type=password autocomplete=new-password>' : ''}<button>Submit</button></form>
        <script>window.submissions=0;document.forms[0].onsubmit=e=>{e.preventDefault();window.submissions++;
        if(location.pathname==='/failed'){const error=document.createElement('p');error.role='alert';error.textContent='Incorrect fixture password';document.body.append(error)}
        else if(location.pathname==='/redirect-login'){location.href='/success'}else document.forms[0].remove()}</script>`,
      { headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' } });
    }
    await partition.protocol.handle('https', fixture);
    await partition.protocol.handle('http', fixture);
    const window = BrowserWindow.getAllWindows()[0];
    window.setBounds({ x: 70, y: 45, width: 1020, height: 720 });
    window.webContents.setBackgroundThrottling(false);
    window.focus();
  });

  let pageURL;
  async function documentEval(code) {
    return app.evaluate(({ webContents }, { url, code }) => {
      const view = webContents.getAllWebContents().find(wc => wc.getURL() === url && !wc.isDestroyed());
      return view?.executeJavaScript(code);
    }, { url: pageURL, code });
  }
  async function until(check, message) {
    const deadline = Date.now() + 8000;
    while (Date.now() < deadline) {
      if (await check()) return;
      await new Promise(resolve => setTimeout(resolve, 100));
    }
    throw new Error(message);
  }
  async function open(url, username = '', password = '') {
    pageURL = url;
    await invoke('navigate', { input: url });
    await until(async () => documentEval("document.readyState==='complete' && !!document.forms[0]"), 'Fixture did not load');
    await app.evaluate(({ webContents, BrowserWindow }, url) => {
      const win = BrowserWindow.getAllWindows()[0];
      win.focus();
      webContents.getAllWebContents().find(wc => wc.getURL() === url)?.focus();
    }, url);
    await documentEval(`document.querySelector('[name=account]').value=${JSON.stringify(username)};
      for(const el of document.querySelectorAll('[type=password]')) el.value=${JSON.stringify(password)};
      document.querySelector('[name=account]').focus(); true`);
  }
  const snapshot = () => invoke('snapshot');
  async function quickHint() {
    try { await id('quick-fill').waitFor(); }
    catch (error) {
      const snap = await snapshot(), tab = snap.tabs.find(tab => tab.id === snap.activeId);
      const binding = { tabId: tab.id, expectedUrl: tab.url, documentRevision: tab.documentRevision, viewportRevision: snap.viewportRevision };
      const hint = await invoke('credentialHint', binding).catch(error => String(error.message));
      const focus = await app.evaluate(({ BrowserWindow }) => { const win = BrowserWindow.getAllWindows()[0]; return { focused: win.isFocused(), minimized: win.isMinimized() }; });
      const page = await documentEval('({href:location.href,focused:document.hasFocus(),active:document.activeElement?.tagName,type:document.activeElement?.type,visibility:document.visibilityState})');
      console.error('MICA_LOCAL_HINT_DIAGNOSTICS', JSON.stringify({ url: pageURL, hint, focus, page,
        matchingOrigins: snap.credentials.map(row => new URL(row.url).origin) }));
      throw error;
    }
  }
  async function submit(label) {
    await app.evaluate(async ({webContents, BrowserWindow}, url) => {
      const page = webContents.getAllWebContents().find(wc => wc.getURL() === url && !wc.isDestroyed());
      BrowserWindow.getAllWindows()[0].focus(); page.focus();
      const point = await page.executeJavaScript("(()=>{const r=document.querySelector('form button').getBoundingClientRect();return {x:Math.round(r.x+r.width/2),y:Math.round(r.y+r.height/2)}})()");
      page.sendInputEvent({type:'mouseDown',button:'left',clickCount:1,...point});
      page.sendInputEvent({type:'mouseUp',button:'left',clickCount:1,...point});
    }, pageURL);
    if (label) {
      try { await shown('confirm', label); }
      catch (error) {
        const diagnostics = await app.evaluate(() => globalThis.micaCredentialDiagnostics);
        const page = await documentEval('({forms:document.forms.length,submissions:window.submissions,focused:document.hasFocus(),visibility:document.visibilityState})');
        console.error('MICA_CREDENTIAL_DIAGNOSTICS', JSON.stringify({diagnostics,page}));
        throw error;
      }
    }
  }
  const confirm = () => id('confirm').click();

  await open(origin + '/register', 'fixture-first', initialPassword);
  await new Promise(resolve => setTimeout(resolve, 1200));
  assert.equal(await id('prompt').count(), 0, 'Typing or registration page alone offered saving');
  assert.equal((await snapshot()).credentials.length, 0);
  await submit('加密保存');
  assert.equal((await snapshot()).credentials.length, 0);
  await id('dismiss').click();
  await id('prompt').waitFor({ state: 'hidden' });
  assert.equal((await snapshot()).credentials.length, 0, 'Cancel wrote a credential');

  await open(origin + '/register-first', 'fixture-first', initialPassword);
  await submit('加密保存');
  await confirm();
  await shown('prompt', '已加密保存到本机');
  const [first] = (await snapshot()).credentials;
  assert.equal(first.url, origin + '/');
  assert.equal(first.username, 'fixture-first');
  assert.ok(!('password' in first));

  await open(origin + '/register-second', 'fixture-second', secondPassword);
  await submit('加密保存');
  await confirm();
  await shown('prompt', '已加密保存到本机');
  assert.equal((await snapshot()).credentials.length, 2);

  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(632, 560));
  await open(origin + '/login');
  await id('accounts').selectOption(first.id);
  assert.equal(await documentEval("document.querySelector('[name=pass]').value"), '', 'Password filled without consent');
  assert.ok(await id('prompt').evaluate(node => node.scrollWidth <= node.clientWidth &&
    [...node.querySelectorAll('select,button')].every(el => el.getBoundingClientRect().right <= node.getBoundingClientRect().right)),
  'Controls overflow the narrow window');
  await id('quick-fill').click();
  await shown('prompt', '已填入登录信息');
  assert.deepEqual(await documentEval('[document.forms[0].account.value,document.forms[0].pass.value,window.submissions]'),
    ['fixture-first', initialPassword, 0]);

  await open(origin + '/update', 'fixture-first', updatedPassword);
  await submit('确认更新');
  await confirm();
  await shown('prompt', '密码已更新');
  const change = await snapshot();
  assert.equal(change.credentials.length, 2);
  assert.ok(change.credentials.some(row => row.id === first.id));
  assert.ok(!JSON.stringify(change).includes(updatedPassword));
  assert.ok(!fs.readFileSync(path.join(profile, 'passwords.enc'), 'utf8').includes(updatedPassword));

  await open(origin + '/last-login');
  await id('accounts').selectOption(first.id);
  await id('quick-fill').click();
  await shown('prompt', '已填入登录信息');
  assert.deepEqual(await documentEval('[document.forms[0].account.value,document.forms[0].pass.value,window.submissions]'),
    ['fixture-first', updatedPassword, 0]);

  await open(origin + '/switch-test', 'fixture-first', initialPassword);
  await submit('确认更新');
  await open('https://other.mica.example/login');
  await new Promise(resolve => setTimeout(resolve, 1000));
  assert.equal(await id('confirm').count(), 0, 'Site switch retained the old draft');
  assert.equal(await id('quick-fill').count(), 0, 'Different origin was offered an account');
  assert.equal(await id('prompt').count(), 0, 'Unsaved origin displayed a quick hint');
  await open(origin + '/failed', 'fixture-first', 'fixture-wrong-password');
  await submit();
  await new Promise(resolve => setTimeout(resolve, 1500));
  assert.equal(await id('confirm').count(), 0, 'Failed login offered to save');
  await open(origin + '/redirect-login', 'fixture-new-after-navigation', 'fixture-navigation-password');
  await submit('加密保存');
  pageURL = origin + '/success';
  await confirm();
  await shown('prompt', '已加密保存到本机');
  assert.equal((await snapshot()).credentials.length, 3, 'Same-origin completion lost the submitted draft');
  await open(origin + '/cross-site');
  await id('prompt').waitFor({ state: 'hidden' });
  const cross = await snapshot();
  const tab = cross.tabs.find(tab => tab.id === cross.activeId);
  assert.equal(await invoke('credentialHint', { tabId: tab.id, expectedUrl: tab.url,
    documentRevision: tab.documentRevision, viewportRevision: cross.viewportRevision }), null);
  assert.equal(cross.credentialRevision, change.credentialRevision + 1, 'Unexpected vault mutation');
  const localOrigin = 'http://localhost:3007';
  const localPassword = 'fixture-local-only-44';
  const local = await invoke('saveCredential', { revision: cross.credentialRevision,
    credential: { label: 'Loopback fixture', url: localOrigin + '/', username: 'fixture-local-user', password: localPassword } });
  await open(localOrigin + '/login');
  await quickHint();
  assert.deepEqual(await documentEval('[document.forms[0].account.value,document.forms[0].pass.value,window.submissions]'), ['', '', 0]);
  await chrome.screenshot({ path: path.join(output, 'localhost-password-hint.png') });
  const pageImage = await app.evaluate(async ({ BrowserWindow, webContents }, url) => {
    const win = BrowserWindow.getAllWindows()[0], wc = webContents.getAllWebContents().find(wc => wc.getURL() === url);
    const view = win.contentView.children.find(view => view.webContents === wc), bounds = view?.getBounds();
    if (!bounds || bounds.width < 200 || bounds.height < 100) throw new Error('Local login page view is not attached');
    const image = await wc.capturePage(), bitmap = image.toBitmap();
    let painted = 0;
    for (let i = 0; i < bitmap.length; i += 4) if (Math.min(bitmap[i], bitmap[i + 1], bitmap[i + 2]) < 220) painted++;
    return { png: image.toPNG().toString('base64'), painted, size: image.getSize() };
  }, pageURL);
  assert.ok(pageImage.painted > 100 && pageImage.size.width >= 200 && pageImage.size.height >= 100, 'Local fixture page screenshot is blank');
  fs.writeFileSync(path.join(output, 'localhost-login-page.png'), Buffer.from(pageImage.png, 'base64'));
  await id('quick-fill').click(); await shown('prompt', '已填入登录信息');
  assert.deepEqual(await documentEval('[document.forms[0].account.value,document.forms[0].pass.value,window.submissions]'),
    ['fixture-local-user', localPassword, 0]);
  for (const url of ['http://localhost:3008/login', 'https://localhost:3007/login', 'http://127.0.0.1:3007/login', 'http://localhost.evil.example:3007/login']) {
    await open(url); await new Promise(resolve => setTimeout(resolve, 1000));
    assert.equal(await id('quick-fill').count(), 0, 'Another local service was offered a saved password');
    const snap = await snapshot(), active = snap.tabs.find(tab => tab.id === snap.activeId);
    await assert.rejects(invoke('fillCredential', { id: local.id, focused: true, tabId: active.id, expectedUrl: active.url,
      documentRevision: active.documentRevision, viewportRevision: snap.viewportRevision }), /MICA_ACTION_ERROR_V1:PERMISSION_DENIED/);
    assert.equal(await documentEval("document.querySelector('[name=pass]').value"), '');
  }
  for (const localOrigin of ['http://127.0.0.1:3007', 'http://[::1]:3007']) {
    const snap = await snapshot();
    await invoke('saveCredential', { revision: snap.credentialRevision,
      credential: { label: 'Local alias fixture', url: localOrigin + '/', username: 'fixture-alias', password: 'fixture-alias-only' } });
    await open(localOrigin + '/login'); await quickHint();
    await id('quick-fill').click(); await shown('prompt', '已填入登录信息');
    assert.deepEqual(await documentEval('[document.forms[0].account.value,document.forms[0].pass.value,window.submissions]'),
      ['fixture-alias', 'fixture-alias-only', 0]);
  }
  await open(localOrigin + '/register-new', 'fixture-local-new-user', 'fixture-local-new-only');
  await submit('加密保存'); await confirm(); await shown('prompt', '已加密保存到本机');
  const savedLocal = (await snapshot()).credentials.find(row => row.username === 'fixture-local-new-user');
  assert.equal(savedLocal.url, localOrigin + '/', 'Local login was incorrectly saved as HTTPS');
  await app.evaluate(({ BrowserWindow }) => BrowserWindow.getAllWindows()[0].setSize(1020, 720));
  await open(localOrigin + '/login');
  await chrome.getByTestId('open-credentials').click();
  await id('new').click();
  assert.equal(await id('url').inputValue(), localOrigin + '/', 'New password draft lost the HTTP origin');
  const final = await snapshot();
  assert.ok(!JSON.stringify(final).includes(localPassword));
  assert.ok(!fs.readFileSync(path.join(profile, 'passwords.enc'), 'utf8').includes(localPassword));
  const asar = executable ? path.join(path.dirname(path.resolve(executable)), 'resources', 'app.asar') : null;
  const receipt = { version: appInfo.version, executable: executable ? path.resolve(executable) : null,
    asarSha256: asar ? crypto.createHash('sha256').update(fs.readFileSync(asar)).digest('hex') : null,
    saveAfterSubmit: true, failedLoginExcluded: true, exactOrigin: true, loopbackHint: true,
    loopbackFill: true, loopbackSubmitCount: 0, aliases: ['localhost', '127.0.0.1', '::1'],
    portSchemeAndHostIsolation: true, loopbackSave: true, newDraftPreservesOrigin: true,
    snapshotAndDiskEncrypted: true, nonblankPage: true, dailyProfileUsed: false, externalNetwork: false, globalInput: false };
  fs.writeFileSync(path.join(output, 'acceptance.json'), JSON.stringify(receipt, null, 2) + '\n');
  console.log(`MICA_WINDOWS_CREDENTIAL_UI_OK version=${appInfo.version} save-after-submit=true failed-login=excluded origin=exact loopback=true aliases=3 fill-submit=0 new-draft=http width=632`);
}

async function main() {
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-credential-check-'));
  fs.mkdirSync(output, { recursive: true });
  const executablePath = executable ? path.resolve(executable) : undefined;
  let app;
  try {
    app = await _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
      args: [...(executablePath ? [] : [root]), `--user-data-dir=${profile}`, '--disable-features=CalculateNativeWinOcclusion', '--disable-backgrounding-occluded-windows',
        '--disable-renderer-backgrounding', '--disable-background-timer-throttling'], timeout: 25000 });
    await check(app, profile);
  } finally {
    if (app) await app.close();
    const actual = fs.realpathSync(profile);
    assert.ok(actual === profile && path.dirname(actual) === temp && path.basename(actual).startsWith('mica-credential-check-'), 'Profile cleanup refused');
    fs.rmSync(actual, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}

main().catch(error => { console.error('MICA_WINDOWS_CREDENTIAL_UI_FAILED', error.message); process.exitCode = 1; });
