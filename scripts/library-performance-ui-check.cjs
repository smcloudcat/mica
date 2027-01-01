// Offline GUI acceptance; only run on an owned private Win32 desktop/profile.
const MICA_BACKGROUND_TEST = true;
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const crypto = require('node:crypto');
const { _electron } = require('playwright');
const root = path.resolve(__dirname, '..');
const arg = name => process.argv.slice(2).find(value => value.startsWith(name + '='))?.slice(name.length + 1);
const executablePath = arg('--exe') ? path.resolve(arg('--exe')) : undefined;
const output = path.resolve(arg('--out') || '.workbuddy/library-performance-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; no GUI is allowed on the daily desktop.');
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');
const env = { ...process.env }; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const fixture = '<!doctype html><meta name="viewport" content="width=device-width"><title>Display fixture</title><style>body{margin:0;background:#eef3f0;color:#26372f;font:16px system-ui}header{padding:24px;background:#17624d;color:white}main{display:grid;grid-template-columns:repeat(auto-fit,minmax(200px,1fr));gap:12px;padding:16px}article{padding:16px;border:1px solid #84998c}canvas{width:100%;height:120px}</style><header>Display fixture</header><canvas width="800" height="120"></canvas><main>' +
  Array.from({ length: 30 }, (_, i) => '<article>Record ' + i + '<p>Responsive text and scrolling content.</p></article>').join('') +
  '</main><script>window.framesDrawn=0;function draw(){const c=document.querySelector("canvas").getContext("2d");c.fillStyle="#dc6173";c.fillRect(0,0,800,120);c.fillStyle="#17624d";c.fillRect((framesDrawn++*5)%760,10,40,100);requestAnimationFrame(draw)}draw()</script>';
async function main() {
  assert.ok(!fs.existsSync(path.join(output, 'acceptance.json')), 'Keep earlier receipts'); fs.mkdirSync(output, { recursive: true });
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-library-performance-'));
  const file = path.join(profile, 'bookmarks.json'), dataFile = path.join(profile, 'browser.json'), images = {}, displayImages = {};
  const rows = [{ title: 'Original A', url: 'https://a.example/', time: 1 }, { title: 'Original B', url: 'https://b.example/', time: 2 }];
  let app;
  const launch = () => _electron.launch({ executablePath, cwd: executablePath ? path.dirname(executablePath) : root, env,
    args: [...(executablePath ? [] : [root]), '--user-data-dir=' + profile, '--disable-renderer-backgrounding', '--disable-backgrounding-occluded-windows', '--disable-background-timer-throttling'], timeout: 30000 });
  const close = async () => { const owned = app; app = null; await owned.close(); };
  const invoke = async (action, payload = {}) => (await app.firstWindow()).evaluate(([action, payload]) => window.mica.invoke(action, payload), [action, payload]);
  const ready = async () => {
    assert.equal(await app.evaluate(({ app }) => app.getPath('userData')), profile);
    const page = await app.firstWindow(); page.setDefaultTimeout(12000); await page.getByTestId('start-page').waitFor({ timeout: 25000 });
    await app.evaluate(({ app, BrowserWindow, dialog }, file) => {
      const win = BrowserWindow.getAllWindows()[0]; win.setMinimumSize(320,480); win.setSize(1230,930);
      const load = process.getBuiltinModule('node:module').createRequire(app.getAppPath() + '/package.json');
      const nativeFs = load('node:fs'), library = load('./desktop/library.cjs'), { NativeActionError } = load('./shared/action-errors.cjs');
      const rename = nativeFs.renameSync, pick = library.pick;
      globalThis.libraryFixture = { file, fault: '', cancel: false, picks: 0 };
      dialog.showOpenDialog = async () => ({ canceled: globalThis.libraryFixture.cancel, filePaths: [file] });
      nativeFs.renameSync = function(from, to) {
        if (globalThis.libraryFixture.fault && String(to).endsWith('browser.json'))
          throw Object.assign(new Error('PRIVATE path'), { code: globalThis.libraryFixture.fault });
        return rename.call(this, from, to);
      };
      library.pick = async function(...args) {
        const state = globalThis.libraryFixture; state.picks++;
        if (state.fault === 'delay') return new Promise((resolve, reject) => { state.release = () => reject(new NativeActionError('TIMEOUT', 'PRIVATE')); });
        return pick.apply(this,args);
      };
    }, file);
    await page.evaluate(() => { window.fixtureEvents = []; window.mica.onEvent(event => { if (event.type === 'snapshot') window.fixtureEvents.push(event.data); }); });
    return page;
  };
  const fault = value => app.evaluate((_, value) => { globalThis.libraryFixture.fault = value; }, value);
  const error = async (page, scope, code) => {
    await page.getByTestId(`library-${scope}-error-code`).filter({ hasText: code }).waitFor();
    assert.equal(await page.getByTestId('action-error-code').count(), 0);
    assert.doesNotMatch(await page.getByTestId('library-bookmarks').innerText(), /PRIVATE|Error invoking|\[object Object\]/);
  };
  const capture = async (page, label, id) => {
    const win = await app.browserWindow(page);
    for (const size of [[1230,930],[390,844]]) {
      await win.evaluate((win,size) => win.setSize(...size), size); await page.getByTestId(id).scrollIntoViewIfNeeded(); await page.waitForTimeout(150);
      assert.ok(await page.getByTestId('panel-page').evaluate(el => el.scrollWidth <= el.clientWidth + 1));
      assert.ok(await page.getByTestId(id).evaluate(el => { const body = el.querySelector('.ui-notice-body').getBoundingClientRect(), box = el.getBoundingClientRect(); return body.width >= Math.min(180,box.width-64); }));
      const variation = await app.evaluate(async ({ BrowserWindow }) => { const b = (await BrowserWindow.getAllWindows()[0].webContents.capturePage()).getBitmap(); let min=255,max=0;for(let i=0;i<b.length;i+=16){min=Math.min(min,b[i]);max=Math.max(max,b[i]);}return max-min; });
      assert.ok(variation > 60); const name = label + '-' + size[0] + '.png', file = path.join(output,name); await page.screenshot({path:file}); images[name]=digest(file);
    }
    await win.evaluate(win => win.setSize(1230,930));
  };
  try {
    app = await launch(); let page = await ready(); const initial = await invoke('snapshot');
    assert.deepEqual(initial.build,JSON.parse(fs.readFileSync(path.join(root,'dist/build-info.json'),'utf8')));
    await invoke('settings',{restoreSession:false}); await invoke('importBookmarks',{revision:initial.bookmarkRevision,records:rows});
    await page.getByTitle('我的收藏',{exact:true}).click(); const before = fs.readFileSync(dataFile);
    fs.writeFileSync(file,'PRIVATE invalid format'); await page.getByTestId('library-pick').click(); await error(page,'import','INVALID_INPUT');
    assert.deepEqual(fs.readFileSync(dataFile),before); await capture(page,'bookmark-import-invalid','library-import-error');
    await app.evaluate(() => { globalThis.libraryFixture.cancel=true; }); await page.getByTestId('library-import-retry').click();
    await page.waitForFunction(() => !document.querySelector('[data-testid=library-pick]').disabled);
    assert.equal(await page.getByTestId('library-import-error').count(),1);
    await app.evaluate(() => { globalThis.libraryFixture.cancel=false; });
    const document = JSON.stringify({format:'mica-bookmarks-v1',bookmarks:[rows[0],{title:'Imported',url:'https://new.example/',time:3}]}); fs.writeFileSync(file,document);
    await page.getByTestId('library-import-retry').click(); await page.getByTestId('library-confirm').waitFor();
    assert.equal((await invoke('snapshot')).bookmarks.length,2,'Preview wrote records'); await fault('ENOSPC');
    await page.getByTestId('library-confirm').click(); await error(page,'import','DISK_FULL'); assert.deepEqual(fs.readFileSync(dataFile),before);
    await fault(''); await page.getByTestId('library-import-retry').click(); await page.getByTestId('library-confirm').click();
    await page.getByTestId('library-message').filter({hasText:'已新增 1 条'}).waitFor(); assert.equal((await invoke('snapshot')).bookmarks.length,3);
    await page.getByTestId('library-pick').click(); await page.locator('.library-prompt').filter({hasText:'新增 0 条'}).waitFor();
    assert.equal(await page.getByTestId('library-confirm').count(),0); await page.locator('.library-prompt').getByRole('button',{name:'取消',exact:true}).click();
    // Batch failures retain selection and destination; no automatic replay after unrelated state changes.
    await page.getByTestId('bookmark-select').click(); await page.getByLabel('移动到文件夹',{exact:true}).fill('Work');
    const beforeMove=fs.readFileSync(dataFile); await fault('EPERM'); await page.locator('.library-move').getByRole('button',{name:'移动',exact:true}).click();
    await error(page,'move','PERMISSION_DENIED'); assert.equal(await page.locator('.library-check input:checked').count(),3);
    assert.equal(await page.getByLabel('移动到文件夹',{exact:true}).inputValue(),'Work'); assert.deepEqual(fs.readFileSync(dataFile),beforeMove);
    await capture(page,'bookmark-move-failed','library-move-error'); await fault('');
    await page.locator('.library-move').getByRole('button',{name:'移动',exact:true}).click(); await page.getByTestId('library-message').filter({hasText:'已将 3 条'}).waitFor();
    assert.ok((await invoke('snapshot')).bookmarks.every(row=>row.folder==='Work'));
    await page.getByTestId('bookmark-menu').first().click(); await page.getByTestId('bookmark-row-edit').click();
    await page.getByLabel('收藏标题',{exact:true}).fill('Edited draft'); const beforeEdit=fs.readFileSync(dataFile); await fault('ENOSPC');
    await page.locator('.library-edit').getByRole('button',{name:'保存',exact:true}).click(); await error(page,'edit','DISK_FULL');
    assert.equal(await page.getByLabel('收藏标题',{exact:true}).inputValue(),'Edited draft'); assert.deepEqual(fs.readFileSync(dataFile),beforeEdit);
    await capture(page,'bookmark-edit-failed','library-edit-error'); await fault('');
    await page.locator('.library-edit').getByRole('button',{name:'保存',exact:true}).click(); await page.getByTestId('library-message').filter({hasText:'已保存到'}).waitFor();
    // Create another import failure to prove a successful deletion cannot erase an unrelated error.
    fs.writeFileSync(file,'bad'); await page.getByTestId('library-pick').click(); await error(page,'import','INVALID_INPUT');
    await page.getByTestId('bookmark-select').click(); await page.getByTestId('bookmark-remove').click(); const beforeDelete=fs.readFileSync(dataFile);
    await fault('ENOSPC'); await page.getByTestId('library-confirm').click(); await error(page,'remove','DISK_FULL');
    assert.equal(await page.locator('.library-check input:checked').count(),3); assert.deepEqual(fs.readFileSync(dataFile),beforeDelete);
    await capture(page,'bookmark-delete-failed','library-remove-error'); await fault('');
    const state=await invoke('snapshot'); await invoke('editBookmark',{revision:state.bookmarkRevision,url:state.bookmarks[0].url,title:'Changed elsewhere',folder:'Work'});
    await page.locator('.library-prompt').filter({hasText:'列表已变化'}).waitFor(); assert.equal(await page.getByTestId('library-confirm').count(),0);
    await page.locator('.library-prompt').getByRole('button',{name:'取消',exact:true}).click();
    await page.locator('.library-check input').first().check(); await page.getByTestId('bookmark-remove').click();
    assert.equal((await invoke('snapshot')).bookmarks.length,3,'Reconfirmation deleted before explicit approval');
    await page.getByTestId('library-confirm').click(); await page.getByTestId('library-message').filter({hasText:'已移除 1 条'}).waitFor();
    assert.equal(await page.getByTestId('library-import-error').count(),1);
    await fault('delay'); const picks=await app.evaluate(()=>globalThis.libraryFixture.picks);
    await page.getByTestId('library-pick').evaluate(el=>{el.click();el.click();}); await page.getByTestId('library-pending').waitFor();
    assert.equal(await app.evaluate(()=>globalThis.libraryFixture.picks),picks+1);
    await page.getByTestId('open-credentials').click(); await page.getByTitle('我的收藏',{exact:true}).click();
    await app.evaluate(()=>globalThis.libraryFixture.release()); await page.waitForTimeout(150); assert.equal(await page.getByTestId('library-import-error').count(),0); await fault('');
    // A credential edit emits its summary once. Unrelated updates omit it, while explicit snapshots remain full.
    await invoke('saveCredential',{revision:0,credential:{label:'Synthetic',url:'https://render.example/',username:'alice',password:'fixture-only',note:''}});
    await page.waitForTimeout(100); await page.evaluate(()=>{window.fixtureEvents=[];});
    await invoke('settings',{theme:'light'}); await page.waitForTimeout(100);
    const deltas=await page.evaluate(()=>window.fixtureEvents); assert.ok(deltas.length); assert.ok(deltas.every(row=>!Object.hasOwn(row,'credentials')));
    assert.equal((await invoke('snapshot')).credentials.length,1);
    // Real native page rendering, animation, responsive widths and panel return use only local protocol data.
    await app.evaluate(async ({session},body)=>{await session.fromPartition('persist:mica-browser-v1').protocol.handle('https',()=>new Response(body,{headers:{'Content-Type':'text/html; charset=utf-8'}}));},fixture);
    await invoke('navigate',{input:'https://render.example/fixture'});
    await page.getByLabel('返回浏览',{exact:true}).click();
    await page.waitForFunction(()=>!document.querySelector('[data-testid=panel-page]'));
    const wc=()=>app.evaluate(({webContents})=>{const page=webContents.getAllWebContents().find(row=>row.getURL()==='https://render.example/fixture');return page?.executeJavaScript('({frames:window.framesDrawn,width:innerWidth,overflow:document.documentElement.scrollWidth>innerWidth})');});
    for (const width of [1230,632,390]) {
      const win=await app.browserWindow(page);await win.evaluate((win,width)=>win.setSize(width,900),width);await page.waitForTimeout(250);
      const a=await wc();await page.waitForTimeout(250);const b=await wc();assert.ok(b.frames>a.frames);assert.equal(b.overflow,false);
      assert.ok(await app.evaluate(({BrowserWindow})=>BrowserWindow.getAllWindows()[0].contentView.children.some(view=>view.webContents.getURL()==='https://render.example/fixture'&&view.getBounds().width>250)), 'Page was not attached');
      const capture=await app.evaluate(async ({webContents})=>{
        const target=webContents.getAllWebContents().find(page=>page.getURL()==='https://render.example/fixture');
        const image=await target.capturePage(),bytes=image.getBitmap();let pink=0,green=0;
        for(let i=0;i<bytes.length;i+=16){if(Math.abs(bytes[i]-115)<5&&Math.abs(bytes[i+1]-97)<5&&Math.abs(bytes[i+2]-220)<5)pink++;
          if(Math.abs(bytes[i]-77)<5&&Math.abs(bytes[i+1]-98)<5&&Math.abs(bytes[i+2]-23)<5)green++;}
        return {pink,green,png:image.toPNG().toString('base64')};
      });
      assert.ok(capture.pink>500&&capture.green>500,'Native webpage pixels were blank or occluded');
      const name=`display-${width}.png`,shot=path.join(output,name);fs.writeFileSync(shot,Buffer.from(capture.png,'base64'));displayImages[name]=digest(shot);
    }
    const saved=await invoke('snapshot');await close();
    for(let round=1;round<=2;round++){app=await launch();page=await ready();const value=await invoke('snapshot');assert.deepEqual(value.bookmarks,saved.bookmarks);assert.deepEqual(value.credentials,saved.credentials);if(round===1)await close();}
    fs.writeFileSync(path.join(output,'acceptance.json'),JSON.stringify({at:new Date().toISOString(),version:initial.version,buildId:initial.build.id,sourceSha256:initial.build.sourceSha256,
      executable:executablePath||null,asarSha256:executablePath?digest(path.join(path.dirname(executablePath),'resources/app.asar')):null,
      buildIdentity:true,bookmarkErrorCodes:true,pickerCancellation:true,freshPickerRetry:true,previewBeforeWrite:true,duplicateImport:true,
      failurePreservesData:true,selectionAndDraftPreserved:true,staleConfirmationRejected:true,explicitDelete:true,unrelatedSuccessPreservesError:true,
      duplicateClickGuard:true,lateResultOwnership:true,credentialDelta:true,responsivePage:true,animatedPage:true,pagePixelCheck:true,repeatedColdStart:true,coldStartRounds:2,nonblankPanel:true,images,displayImages,
      nativeDialogSelection:'fixture',externalNetwork:false,globalInput:false,dailyProfileUsed:false},null,2),{flag:'wx'});
    console.log('MICA_LIBRARY_PERFORMANCE_OK bookmarks=recoverable deltas=bounded display=responsive coldStarts=2');
  } finally {
    if(app){await app.evaluate(()=>globalThis.libraryFixture?.release?.()).catch(()=>{});await close();}
    const owned=fs.realpathSync(profile);assert.equal(path.dirname(owned),temp);assert.ok(path.basename(owned).startsWith('mica-library-performance-'));fs.rmSync(owned,{recursive:true,force:true});
  }
}
main().catch(error=>{console.error('MICA_LIBRARY_PERFORMANCE_FAILED',error.message);process.exitCode=1;});
