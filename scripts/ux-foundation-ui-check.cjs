// Offline acceptance with synthetic data and a disposable profile. Never use the daily desktop.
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
const output = path.resolve(arg('--out') || '.workbuddy/ux-foundation-source');
if (process.platform === 'win32' && !/^WinSta0\\MicaTest-[a-f0-9]{32}$/.test(process.env.MICA_TEST_DESKTOP || ''))
  throw new Error('Use scripts/run-isolated-desktop.ps1; daily-desktop GUI testing is refused.');
const env = {...process.env}; delete env.ELECTRON_RUN_AS_NODE; delete env.NODE_OPTIONS;
const digest = file => crypto.createHash('sha256').update(fs.readFileSync(file)).digest('hex');

async function main() {
  const temp = fs.realpathSync(os.tmpdir()), profile = fs.mkdtempSync(path.join(temp, 'mica-ux-foundation-'));
  fs.mkdirSync(output, {recursive:true});
  fs.rmSync(path.join(output,'acceptance.json'),{force:true});
  const completed = path.join(profile,'synthetic-completed.bin');
  fs.writeFileSync(completed,'SYNTHETIC_COMPLETED_FILE'); const fileHash = digest(completed);
  // Model the Android-sized boundary on the shared UI without changing Windows's 100-record creation limit.
  fs.writeFileSync(path.join(profile,'downloads.json'),JSON.stringify(Array.from({length:200},(_,i)=>({
    id:`fixture-${i}`,name:`fixture-${String(i).padStart(3,'0')}.bin`,url:`https://download.example.org/${i}`,
    total:24,received:24,speed:0,connections:1,status:'completed',path:completed,
  }))));
  const library = JSON.parse(fs.readFileSync(path.join(root,'tests/fixtures/cold-start-library.json'),'utf8'));
  assert.ok(library?.bookmarks && library.history && library.searchQueries);
  fs.writeFileSync(path.join(profile,'browser.json'),JSON.stringify({bookmarks:library.bookmarks}));
  fs.writeFileSync(path.join(profile,'history.json'),JSON.stringify(library.history));
  fs.writeFileSync(path.join(profile,'search-queries.json'),JSON.stringify(library.searchQueries));
  const backupFormat=require('../shared/backup.cjs');
  const encrypted=path.join(profile,'synthetic-encrypted.json'), oversized=path.join(profile,'synthetic-oversized.json');
  fs.writeFileSync(encrypted,backupFormat.encryptBackup(backupFormat.buildBackup(library),'synthetic-backup-password'));
  fs.writeFileSync(oversized,Buffer.alloc(backupFormat.MAX_BACKUP_BYTES+1,32));
  let app;
  const launch = () => _electron.launch({executablePath,cwd:executablePath ? path.dirname(executablePath) : root,env,
    args:[...(executablePath ? [] : [root]),`--user-data-dir=${profile}`,'--disable-renderer-backgrounding',
      '--disable-backgrounding-occluded-windows','--disable-background-timer-throttling'],timeout:30000});
  const close = async () => { const owned=app; app=null; await owned.close(); };
  const ready = async () => {
    assert.equal(await app.evaluate(({app})=>app.getPath('userData')),profile);
    const page=await app.firstWindow();page.setDefaultTimeout(10000);await page.getByTestId('start-page').waitFor({timeout:25000});
    await app.evaluate(({BrowserWindow,Menu,clipboard,session,app})=>{
      const win=BrowserWindow.getAllWindows()[0];win.setMinimumSize(320,480);win.setSize(1230,930);
      const popup=Menu.prototype.popup;
      Menu.prototype.popup=function(options){
        if (!globalThis.micaUXMenu) return popup.call(this,options);
        const id=globalThis.micaUXMenu;globalThis.micaUXMenu='';
        const item=this.getMenuItemById(id);if(!item)throw new Error('Synthetic menu choice missing');
        item.click();options.callback?.();
      };
      // Clipboard is shared between Win32 desktops. Capture the native write locally instead.
      clipboard.writeText=text=>{globalThis.micaUXDiagnostics=text;};
      const ses=session.fromPartition('persist:mica-browser-v1');
      ses.protocol.handle('https',request=>{
        const url=new URL(request.url);
        if(url.hostname!=='translation.mica.example.org')return new Response('',{status:403});
        return new Response('<!doctype html><meta charset=utf-8><title>Offline article</title><h1>Offline article</h1><p>Preferences fixture.</p>',
          {headers:{'Content-Type':'text/html; charset=utf-8'}});
      });
      globalThis.micaUXRequests=[];
      ses.webRequest.onBeforeRequest((details,callback)=>{
        if(/^https?:/.test(details.url))globalThis.micaUXRequests.push(details.url);
        callback({});
      });
      globalThis.micaUXAppPath=app.getAppPath();
    });
    return page;
  };
  const invoke = async(action,payload={})=>(await app.firstWindow()).evaluate(([action,payload])=>window.mica.invoke(action,payload),[action,payload]);
  const snapshot=()=>invoke('snapshot');
  const section=async(page,id)=>{
    await app.evaluate((_,id)=>{globalThis.micaUXMenu=id;},id);
    await page.getByTestId('more-menu-button').click();
    const fallback=page.getByTestId(id==='tools'?'open-page-tools':'more-'+id);
    if(await fallback.isVisible()) {
      await app.evaluate(()=>{globalThis.micaUXMenu='';});await fallback.click();
    }
    await page.getByTestId('panel-page').waitFor();
  };
  const capture=async(page,label)=>{
    const win=await app.browserWindow(page);
    for(const [width,height] of [[1230,930],[632,720]]) {
      await win.evaluate((win,size)=>win.setSize(...size),[width,height]);await page.waitForTimeout(180);
      const panel=page.getByTestId('panel-page');await panel.evaluate(el=>{el.scrollTop=0;});
      assert.ok(await panel.evaluate(el=>el.scrollWidth<=el.clientWidth+1),label+' overflows');
      const pixels=await app.evaluate(async({BrowserWindow})=>{
        const image=await BrowserWindow.getAllWindows()[0].webContents.capturePage(),bitmap=image.getBitmap();
        let min=255,max=0;for(let i=0;i<bitmap.length;i+=16){min=Math.min(min,bitmap[i]);max=Math.max(max,bitmap[i]);}
        return {size:image.getSize(),range:max-min};
      });
      assert.ok(pixels.size.width>500&&pixels.size.height>400&&pixels.range>60,'Blank GUI capture');
      await page.screenshot({path:path.join(output,`${label}-${width}.png`)});
    }
    await win.evaluate(win=>win.setSize(1230,930));
  };
  try {
    app=await launch();let page=await ready();
    const initial=await snapshot();assert.equal(initial.version,require('../package.json').version);
    for(const key of ['bookmarks','history','searchQueries'])assert.deepEqual(initial[key],library[key],`Initial library missing ${key}`);
    const expected=JSON.parse(fs.readFileSync(path.join(root,'dist/build-info.json'),'utf8'));
    assert.deepEqual(initial.build,expected);
    assert.equal(initial.downloadCapabilities.maxBatch,100);
    await section(page,'settings');await page.getByTestId('settings-group-advanced').click();await page.getByTestId('settings-open-about').click();
    assert.equal(await page.getByTestId('about-channel').innerText(),{local:'本地构建',stable:'稳定',dev:'开发'}[expected.channel]);
    assert.equal(await page.getByTestId('about-build-id').innerText(),initial.build.id);
    await page.getByTestId('copy-diagnostics').click();
    const diagnostic=await app.evaluate(()=>globalThis.micaUXDiagnostics);
    assert.ok(diagnostic.includes(initial.build.id));assert.doesNotMatch(diagnostic,/fixture-|https:\/\/|password|username|\\Users\\/i);
    await capture(page,'about');
    await section(page,'downloads');
    await page.getByLabel('搜索下载文件名').fill('fixture-01');
    assert.equal(await page.locator('.download-item').count(),10);
    await page.getByLabel('全选当前下载结果').check();assert.match(await page.getByTestId('download-controls').innerText(),/已选 10 \/ 10/);
    await page.getByLabel('搜索下载文件名').fill('');
    assert.ok(!(await page.getByLabel('全选当前下载结果').isChecked()));
    await page.getByLabel('下载状态',{exact:true}).selectOption('paused');assert.equal(await page.locator('.download-item').count(),0);
    await page.getByLabel('下载状态',{exact:true}).selectOption('completed');
    assert.equal(await page.locator('.download-item').count(),200);
    await app.evaluate(({app})=>{
      const {DownloadManager}=process.getBuiltinModule('node:module').createRequire(app.getAppPath()+'/package.json')('./desktop/downloads.cjs');
      const batch=DownloadManager.prototype.batch;globalThis.micaUXBatches=[];globalThis.micaUXFail=true;
      DownloadManager.prototype.batch=async function(ids,command){
        globalThis.micaUXBatches.push(ids.length);
        await new Promise(resolve=>setTimeout(resolve,100));
        if(globalThis.micaUXFail&&globalThis.micaUXBatches.length===2){globalThis.micaUXFail=false;throw new Error('ENOSPC PRIVATE_PATH fixture-secret');}
        return batch.call(this,ids,command);
      };
    });
    await page.getByLabel('全选当前下载结果').check();await capture(page,'downloads');
    await page.getByTestId('batch-remove-completed').click();
    await page.getByTestId('action-error-code').filter({hasText:'DISK_FULL'}).waitFor();
    assert.equal((await snapshot()).downloads.length,100);
    assert.deepEqual(await app.evaluate(()=>globalThis.micaUXBatches),[100,100]);
    assert.match(await page.getByTestId('download-batch-progress').innerText(),/未确认 100/);
    assert.doesNotMatch(await page.getByTestId('panel-page').innerText(),/PRIVATE_PATH|fixture-secret|Error invoking/);
    await page.getByTestId('theme-quick-toggle').click();
    assert.equal(await page.getByTestId('action-error-code').innerText(),'DISK_FULL','Unrelated success cleared the error');
    await capture(page,'download-partial');
    await page.getByTestId('batch-remove-completed').click();
    await page.getByTestId('downloads-empty').waitFor();
    assert.equal(await page.getByTestId('action-error-code').count(),0);
    assert.equal(digest(completed),fileHash,'Removing completed records deleted a file');
    assert.deepEqual(await app.evaluate(()=>globalThis.micaUXBatches),[100,100,100]);
    await app.evaluate(({app,dialog},files)=>{
      const load=process.getBuiltinModule('node:module').createRequire(app.getAppPath()+'/package.json');
      const backup=load('./desktop/backup.cjs'), {NativeActionError}=load('./shared/action-errors.cjs');
      globalThis.micaUXPick=null;globalThis.micaUXSave=false;
      dialog.showOpenDialog=async()=>globalThis.micaUXPick ? {canceled:false,filePaths:[globalThis.micaUXPick]} : {canceled:true,filePaths:[]};
      dialog.showSaveDialog=async()=>globalThis.micaUXSave ? {canceled:false,filePath:files.saved} : {canceled:true};
      const write=backup.writeAsync;
      backup.writeAsync=async(...args)=>{
        if(globalThis.micaUXExportFailure) {
          const delay=globalThis.micaUXExportFailure;globalThis.micaUXExportFailure=0;
          await new Promise(resolve=>setTimeout(resolve,delay));
          throw new NativeActionError('DISK_FULL','PRIVATE_PATH fixture-secret');
        }
        return write(...args);
      };
      const {VaultStore}=load('./desktop/vault.cjs'), encode=VaultStore.prototype.encode;
      VaultStore.prototype.encode=function(...args){
        if(globalThis.micaUXVaultFailure){globalThis.micaUXVaultFailure=false;throw new NativeActionError('SAVE_FAILED','PRIVATE_PATH fixture-secret');}
        return encode.apply(this,args);
      };
    },{saved:path.join(profile,'synthetic-export.json')});
    await section(page,'settings');await page.getByTestId('settings-group-migration').click();
    await page.getByTestId('backup-import-pick').click();
    await page.waitForTimeout(180);
    assert.equal(await page.getByTestId('backup-import').count(),0);
    assert.equal(await page.getByTestId('action-error-code').count(),0,'Picker cancellation became an error');
    await app.evaluate((_,file)=>{globalThis.micaUXPick=file;},oversized);
    await page.getByTestId('backup-import-pick').click();
    await page.getByTestId('backup-error-code').filter({hasText:'CAPACITY_EXCEEDED'}).waitFor();
    await page.getByTestId('theme-quick-toggle').click();
    assert.equal(await page.getByTestId('backup-error-code').innerText(),'CAPACITY_EXCEEDED');
    await app.evaluate((_,file)=>{globalThis.micaUXPick=file;},encrypted);
    await page.getByTestId('backup-import-pick').click();await page.getByTestId('backup-import').waitFor();
    assert.equal(await page.getByTestId('backup-error-code').count(),0);
    const beforePreview=await snapshot();
    await page.getByTestId('restore-passphrase').fill('synthetic-wrong-password');
    await page.getByTestId('backup-preview').click();
    await page.getByTestId('backup-error-code').filter({hasText:'DECRYPT_FAILED'}).waitFor();
    assert.equal(await page.getByTestId('restore-passphrase').inputValue(),'synthetic-wrong-password');
    assert.equal(await page.getByTestId('backup-import').count(),1,'Wrong password discarded the selected backup');
    await page.getByTestId('backup-export-plain').click();await page.waitForTimeout(180);
    assert.equal(await page.getByTestId('backup-error-code').innerText(),'DECRYPT_FAILED','Unrelated export cancellation cleared restore error');
    await capture(page,'backup-wrong-password');
    await page.getByTestId('restore-passphrase').fill('synthetic-backup-password');
    await page.getByTestId('backup-preview').click();await page.getByTestId('backup-preview-result').waitFor();
    assert.equal(await page.getByTestId('backup-error-code').count(),0);
    const afterPreview=await snapshot();
    for(const key of ['bookmarks','history','searchQueries','credentials','scripts'])assert.deepEqual(afterPreview[key],beforePreview[key]);
    await page.getByTestId('backup-restore').getByRole('button',{name:'取消',exact:true}).click();
    await page.getByTestId('backup-export-plain').click();await page.waitForTimeout(180);
    assert.equal(await page.getByTestId('backup-error-code').count(),0,'Export cancellation became an error');
    await app.evaluate(()=>{globalThis.micaUXSave=true;globalThis.micaUXExportFailure=150;});
    await page.getByTestId('backup-export-plain').click();
    await page.getByTestId('backup-error-code').filter({hasText:'DISK_FULL'}).waitFor();
    assert.doesNotMatch(await page.getByTestId('backup-error').innerText(),/PRIVATE_PATH|fixture-secret|Error invoking|MICA_ACTION_ERROR/);
    await page.getByTestId('backup-export-plain').click();
    await page.getByTestId('backup-message').filter({hasText:'已导出'}).waitFor();
    assert.equal(await page.getByTestId('backup-error-code').count(),0);
    await app.evaluate(()=>{globalThis.micaUXExportFailure=900;});
    await page.getByTestId('backup-export-plain').click();
    await page.getByTestId('sidebar-new-tab').click();await page.getByTestId('start-page').waitFor();await page.waitForTimeout(1200);
    assert.equal(await page.getByTestId('action-error-code').count(),0,'Late export error leaked to a different page');
    await page.getByTestId('open-credentials').click();await page.getByTestId('credential-new').click();
    for(const [id,value] of [['label','Synthetic account'],['url','https://account.example.org/'],['username','fixture-user'],['password','synthetic-vault-password']])
      await page.getByTestId('credential-'+id).fill(value);
    await app.evaluate(()=>{globalThis.micaUXVaultFailure=true;});
    await page.getByTestId('credential-save').click();
    await page.getByTestId('action-error-code').filter({hasText:'SAVE_FAILED'}).waitFor();
    assert.equal((await snapshot()).credentials.length,0);
    assert.equal(await page.getByTestId('credential-password').inputValue(),'synthetic-vault-password');
    await capture(page,'credential-save-retry');
    await page.getByTestId('credential-save').click();
    await page.getByTestId('credential-message').filter({hasText:'已用系统加密保存'}).waitFor();
    assert.equal(await page.getByTestId('action-error-code').count(),0);
    const vault=await snapshot();assert.equal(vault.credentials.length,1);
    assert.doesNotMatch(JSON.stringify(vault.credentials)+fs.readFileSync(path.join(profile,'passwords.enc'),'utf8'),/synthetic-vault-password/);
    await assert.rejects(invoke('saveCredential',{revision:vault.credentialRevision-1,credential:{}}),/MICA_ACTION_ERROR_V1:STALE_DOCUMENT/);
    await invoke('removeCredential',{revision:vault.credentialRevision,id:vault.credentials[0].id});
    await invoke('navigate',{input:'https://translation.mica.example.org/article'});
    await page.waitForTimeout(450);
    await section(page,'tools');await page.getByTestId('open-translate').click();
    await page.getByTestId('translation-preferences-save').waitFor();
    assert.ok(await page.getByTestId('translation-preferences-save').isDisabled());
    await page.getByLabel('翻译目标语言').selectOption('ja');await page.getByRole('button',{name:'仅看译文',exact:true}).click();
    assert.ok(await page.getByTestId('translation-preferences-save').isEnabled());
    await page.getByTestId('translation-consent').check();
    assert.ok(await page.getByTestId('confirm-translate').isEnabled(),'Preferences required saving before manual translation');
    await page.getByTestId('translation-settings-toggle').click();
    await app.evaluate(({app,session})=>{
      const load=process.getBuiltinModule('node:module').createRequire(app.getAppPath()+'/package.json');
      const {ENDPOINT}=load('./desktop/translation.cjs');
      globalThis.micaUXTranslationTests=0;
      session.fromPartition('persist:mica-browser-v1').fetch=async url=>{
        if(url!==ENDPOINT)throw new Error('Unexpected synthetic endpoint');
        if(++globalThis.micaUXTranslationTests===1)throw Object.assign(new Error('timeout PRIVATE_PATH fixture-secret'),{name:'TimeoutError'});
        return new Response(JSON.stringify([[['你好','Hello world.']]]),{headers:{'Content-Type':'application/json'}});
      };
    });
    await page.getByTestId('translation-settings-test').click();
    await page.locator('.translation-error').filter({hasText:'操作超时'}).waitFor();
    assert.doesNotMatch(await page.locator('.translation-error').innerText(),/PRIVATE_PATH|fixture-secret|Error invoking/);
    await page.getByTestId('translation-settings-test').click();
    await page.getByTestId('translation-settings-message').filter({hasText:'连接成功'}).waitFor();
    assert.equal(await page.locator('.translation-error').count(),0);
    assert.equal(await app.evaluate(()=>globalThis.micaUXTranslationTests),2);
    await page.getByLabel('翻译服务',{exact:true}).selectOption('ai');
    await page.getByLabel('AI 翻译接口',{exact:true}).fill('https://draft.example.org/v1/chat/completions');
    await page.getByLabel('AI 翻译模型',{exact:true}).fill('unsaved-fixture');
    await page.getByTestId('translation-preferences-save').click();
    await page.getByTestId('translation-settings-message').filter({hasText:'语言与显示偏好已保存'}).waitFor();
    assert.ok(await page.getByTestId('translation-preferences-save').isDisabled());
    assert.equal(await page.getByLabel('AI 翻译模型',{exact:true}).inputValue(),'unsaved-fixture','Preference save discarded a service draft');
    await page.getByTestId('translation-settings-toggle').click();
    await capture(page,'translation-preferences');
    const settings=await invoke('translationSettings',{operation:'get'});assert.equal(settings.target,'ja');assert.equal(settings.mode,'translated');
    assert.equal(settings.autoTranslate,false);assert.equal(settings.provider,'google');
    const requests=await app.evaluate(()=>globalThis.micaUXRequests);
    assert.ok(requests.length>0&&requests.every(url=>new URL(url).hostname==='translation.mica.example.org'),'Saving preferences sent a provider request');
    await invoke('navigate',{input:'mica://newtab'});
    const expectedLibrary=await snapshot();await close();
    for(let round=0;round<2;round++) {
      app=await launch();page=await ready();
      const state=await snapshot();
      for(const key of ['bookmarks','history','searchQueries'])assert.deepEqual(state[key],expectedLibrary[key],`Cold start changed ${key}`);
      const prefs=await invoke('translationSettings',{operation:'get'});assert.equal(prefs.target,'ja');assert.equal(prefs.mode,'translated');
      assert.equal(state.downloads.length,0);assert.equal(state.build.id,initial.build.id);
      if(round===1) {
        await invoke('navigate',{input:'https://translation.mica.example.org/article'});await page.waitForTimeout(450);
        await section(page,'tools');await page.getByTestId('open-translate').click();
        assert.equal(await page.getByLabel('翻译目标语言').inputValue(),'ja');
        assert.equal(await page.getByRole('button',{name:'仅看译文',exact:true}).getAttribute('aria-pressed'),'true');
        assert.ok(await page.getByTestId('translation-preferences-save').isDisabled());
      }
      await close();
    }
    fs.writeFileSync(path.join(output,'acceptance.json'),JSON.stringify({version:initial.version,buildId:initial.build.id,
      executable:executablePath||require('electron'),asarSha256:executablePath?digest(path.join(path.dirname(executablePath),'resources/app.asar')):null,
      buildIdentity:true,diagnosticsRedacted:true,clipboardIsolated:true,batch200:true,batchFailureRetry:true,downloadFilters:true,
      unrelatedSuccessPreservesError:true,completedFileRetained:true,translationPreferences:true,coldStartRounds:2,
      nativeErrorProtocol:true,backupWrongPasswordRetry:true,backupCapacityRetry:true,pickerCancellation:true,
      exportFailureRetry:true,lateErrorContext:true,credentialSaveRetry:true,translationTimeoutRetry:true,
      repeatedColdStart:true,nonblankPanel:true,externalNetwork:false,globalInput:false,dailyProfileUsed:false},null,2));
    console.log('MICA_UX_FOUNDATION_OK batch=200 partial-retry=true native-errors=8 preferences=cold-start-2 clipboard=isolated');
  } finally {
    if(app)await app.close();
    assert.equal(path.dirname(profile),temp);assert.ok(path.basename(profile).startsWith('mica-ux-foundation-'));
    assert.equal(fs.realpathSync(profile),profile);fs.rmSync(profile,{recursive:true,maxRetries:5,retryDelay:300});
  }
}
main().catch(error=>{console.error('MICA_UX_FOUNDATION_FAILED',error.stack);process.exitCode=1;});
