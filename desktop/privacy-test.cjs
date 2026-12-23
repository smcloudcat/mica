// Opt-in offline acceptance test. main.cjs allocates a disposable userData path first.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const { once } = require('node:events');

async function run({ dispatch, activeTab, snapshot, partition, window, dataPath, privateSession, cleanup, dialog }) {
  const chrome = window.webContents;
  // An occluded runner or renderer failure must fail the test rather than hang CI.
  const evaluate = async expression => {
    let timer;
    try {
      return await Promise.race([chrome.executeJavaScript(expression), new Promise((_,reject) => {
        timer = setTimeout(() => reject(new Error(`No renderer response: ${expression.slice(0,180)}`)),15000);
      })]);
    } finally { clearTimeout(timer); }
  };
  const wait = async expression => {
    const ok = await evaluate(`new Promise(resolve => {
      const end = Date.now() + 9000;
      function check(){ if (${expression}) return resolve(true);
        if(Date.now() > end) return resolve(false); setTimeout(check, 30); } check();
    })`);
    assert.ok(ok, `Privacy UI timed out: ${expression}`);
  };
  const click = async selector => {
    await wait(`document.querySelector('${selector}')`);
    await evaluate(`document.querySelector('${selector}').click()`);
  };
  const waitForPage = async wc => {
    const end = Date.now() + 9000;
    while (Date.now() < end) {
      const views = window.contentView.children;
      if (views.length === 1 && views[0].webContents === wc && views[0].getBounds().width > 0) return;
      await evaluate('new Promise(resolve => requestAnimationFrame(() => resolve(true)))');
    }
    assert.fail('current native page was not reattached after a tab change');
  };
  const typeDraft = async (selector, text) => {
    const query = `document.querySelector(${JSON.stringify(selector)})`;
    await wait(query);
    await evaluate(`(() => {
      const input = ${query};
      const setter = Object.getOwnPropertyDescriptor(Object.getPrototypeOf(input), 'value').set;
      setter.call(input, ${JSON.stringify(text)});
      input.dispatchEvent(new Event('input', {bubbles:true}));
    })()`);
    await wait(`${query}?.value === ${JSON.stringify(text)}`);
  };
  const layout = async (panel, width) => {
    await wait(`document.querySelector('[data-testid="${panel}"]') && Math.abs(innerWidth-${width})<=1`);
    const overflow = await evaluate(`new Promise(resolve => requestAnimationFrame(()=>requestAnimationFrame(()=>{
      const boxes = document.querySelectorAll('.app,.toolbar,.address-bar,.main-shell,.panel-page,.privacy-card,.privacy-panel,.private-home,.hero-search,.address-menu,.library,.library-edit,.library-filter,.collection-list,.collection-item,.library-summary,.library-prompt');
      resolve([...boxes].filter(el=>el.scrollWidth>el.clientWidth+1 || el.getBoundingClientRect().right>innerWidth+1).map(el=>el.className));
    })))`);
    assert.deepEqual(overflow, [], `${panel} overflows ${width}px: ${overflow.join(',')}`);
  };
  if (chrome.isLoadingMainFrame()) await once(chrome,'did-finish-load');
  await wait('document.querySelector(".app")');
  const regular = activeTab().id;
  const site = 'news.localhost', ad = 'ads.localhost';
  let hits = 0;
  const server = http.createServer((req,res) => {
    res.setHeader('Cache-Control','no-store');
    if (req.url === '/unit.js') {
      hits++;
      res.setHeader('Content-Type','text/javascript');
      return res.end('window.unitLoaded = true;');
    }
    res.setHeader('Content-Type','text/html');
    res.end(`<!doctype html><title>Local fixture</title><script src="http://cdn.${ad}:${server.address().port}/unit.js"></script><body>Local only</body>`);
  });
  server.listen(0,'127.0.0.1');
  await once(server,'listening');
  try {
    const origin = `http://${site}:${server.address().port}`;
    const load = async (route, blocked) => {
      const before = hits;
      await dispatch('navigate', {input:origin+route});
      const tab = activeTab();
      assert.equal(tab.error,'', 'loopback fixture navigation failed');
      const wc = tab.view.webContents;
      assert.equal(wc.getTitle(),'Local fixture');
      assert.equal(await wc.executeJavaScript('!!window.unitLoaded'),!blocked,'subresource execution');
      assert.equal(hits-before,blocked ? 0 : 1,'actual server requests');
      assert.equal(tab.blockedCount,blocked ? 1 : 0,'counter resets on main navigation');
      return wc;
    };
    const policy = { enabled:true, custom:[ad], allow:[] };
    await dispatch('setAdBlock',policy);
    await assert.rejects(dispatch('setAdBlock',{...policy,custom:['*.localhost']}));
    assert.deepEqual(JSON.parse(fs.readFileSync(dataPath('adblock.json'),'utf8')),policy);
    const normal = await load('/regular',true);
    await normal.executeJavaScript(`localStorage.test='normal'; document.cookie='fixture=normal; path=/'`);
    await click('[data-testid="open-privacy"]');
    await click('[data-testid="allow-site"]');
    await wait(`document.querySelector('[data-testid="allow-site"]')?.textContent==='恢复拦截'`);
    assert.deepEqual(snapshot().adBlock.allow,[site]);
    const reloaded = once(normal, 'did-finish-load');
    await click('[data-testid="privacy-reload"]');
    await reloaded;
    await wait(`!document.querySelector('[data-testid="privacy-panel"]')`);
    assert.equal(await normal.executeJavaScript('!!window.unitLoaded'),true);
    await load('/allow',false);
    await dispatch('setAdBlock',{...policy,enabled:false});
    await load('/off',false);
    await dispatch('setAdBlock',policy);
    await load('/back',true);
    // Exercise real IPC, React editing, keyboard navigation and native page stacking.
    window.setMinimumSize(340,500);
    const key = code => evaluate(`document.querySelector('.address-bar input').dispatchEvent(new KeyboardEvent('keydown',{key:${JSON.stringify(code)},bubbles:true,cancelable:true}))`);
    const enterAddress = async text => {
      await evaluate(`document.querySelector('.address-bar input').focus()`);
      await typeDraft('.address-bar input', text);
    };
    const shortcut = async (key,shiftKey=false) => evaluate(`window.dispatchEvent(new KeyboardEvent('keydown',{key:${JSON.stringify(key)},ctrlKey:true,shiftKey:${shiftKey},cancelable:true}))`);
    await waitForPage(normal);
    await wait(`document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    assert.ok(snapshot().history.some(row => row.title === 'Local fixture' && row.url === origin+'/back'));
    await click('[aria-label="收藏此页面"]');
    await wait(`document.querySelector('[aria-label="已收藏"]')`);
    await shortcut('O',true);
    await click('[aria-label="编辑收藏"]');
    await typeDraft('.library-edit input[maxlength="160"]','Reading list 资料');
    await typeDraft('.library-edit input[maxlength="40"]','课外阅读');
    for (const width of [395,627,820,1430]) {
      window.setContentSize(width,900);
      await layout('library-bookmarks',width);
    }
    await click('.library-edit .primary');
    await wait(`document.querySelector('.collection-item em')?.textContent.includes('课外阅读')`);
    const saved = JSON.parse(fs.readFileSync(dataPath('browser.json'),'utf8')).bookmarks[0];
    assert.equal(saved.folder,'课外阅读'); assert.equal(saved.title,'Reading list 资料');
    assert.equal(saved.url,origin+'/back');
    await typeDraft('[data-testid="library-query"]','课外 资料');
    await wait(`document.querySelectorAll('.collection-item').length===1`);
    // Stub only the system's picker, inside the disposable test profile. The
    // data path, renderer preview, confirmation and native merge are real.
    console.log('MICA_LIBRARY_EDIT_OK');
    const {showSaveDialog,showOpenDialog} = dialog;
    const backupFile = dataPath('library-fixture.json');
    try {
      const save = async () => ({canceled:false,filePath:backupFile});
      const open = async () => ({canceled:false,filePaths:[backupFile]});
      dialog.showSaveDialog = save; dialog.showOpenDialog = open;
      assert.equal(dialog.showSaveDialog,save);
      assert.equal(dialog.showOpenDialog,open);
      await click('[data-testid="library-export"]');
      await wait(`document.querySelector('.library-message')?.textContent.includes('已导出')`);
      const backup = JSON.parse(fs.readFileSync(backupFile,'utf8'));
      assert.deepEqual(backup,{format:'mica-bookmarks-v1',bookmarks:[saved]});
      const addition = {title:'Fixture only',time:1500000000000,url:origin+'/saved',folder:'Testing'};
      backup.bookmarks.push(addition, {...addition,url:'file:///not-a-website'});
      fs.writeFileSync(backupFile,JSON.stringify(backup));
      await click('[data-testid="library-pick"]');
      await wait(`document.querySelector('.library-prompt')?.textContent.includes('新增 1 条，跳过重复 1 条、无效 1 条')`);
      assert.deepEqual(snapshot().bookmarks,[saved]);
      await click('[data-testid="library-confirm"]');
      await wait(`document.querySelectorAll('.collection-item').length===2`);
      assert.deepEqual(snapshot().bookmarks,[saved,addition]);
      await evaluate(`(()=>{const s=document.querySelector('[aria-label="筛选文件夹"]');s.value=':Testing';s.dispatchEvent(new Event('change',{bubbles:true}));})()`);
      await wait(`document.querySelectorAll('.collection-item').length===1 && document.querySelector('.collection-item strong')?.textContent==='Fixture only'`);
    } finally { dialog.showOpenDialog=showOpenDialog; dialog.showSaveDialog=showSaveDialog; }
    console.log('MICA_LIBRARY_BACKUP_OK preview=confirmed duplicate=skipped invalid=skipped picker=stub');
    await click('[aria-label="返回浏览"]');
    await waitForPage(normal);
    const beforeMatches = hits;
    await enterAddress('资料');
    await wait(`document.querySelector('[data-source="bookmark"]')`);
    for (const width of [395,627,820,1430]) {
      window.setContentSize(width,900);
      await layout('address-menu',width);
      assert.equal(window.contentView.children.length,0,'suggestions cover the website');
      // A desktop -> narrow resize animates the sidebar out over 220 ms.
      await evaluate(`Promise.allSettled(document.querySelector('.sidebar').getAnimations().map(a=>a.finished)).then(()=>true)`);
      const hitTest = await evaluate(`(()=>{
        const b=document.querySelector('[role="option"]'),r=b.getBoundingClientRect();
        const target=document.elementFromPoint(r.x+15,r.y+15);
        return {ok:b.contains(target),width:innerWidth,blocking:target?.closest('div,aside,form,header,main')?.className,x:r.x,y:r.y};
      })()`);
      assert.ok(hitTest.ok, `suggestion was not clickable: ${JSON.stringify(hitTest)}`);
    }
    await key('Escape');
    await wait(`!document.querySelector('.address-menu') && document.querySelector('.address-bar input').value===${JSON.stringify(origin+'/back')}`);
    await waitForPage(normal);
    const extraNormal = await dispatch('newTab',{isPrivate:false});
    await wait(`document.querySelector('[aria-label="搜索世界"]')`);
    await enterAddress('课外阅读');
    await wait(`document.querySelectorAll('[role="option"]').length===1 && document.querySelector('[data-source="tab"]')`);
    await key('ArrowDown');
    await wait(`document.querySelector('[role="option"][aria-selected="true"]')`);
    await key('Enter');
    await waitForPage(normal);
    assert.equal(activeTab().id,regular);
    assert.equal(hits,beforeMatches,'choosing an existing tab did not reload it');
    await dispatch('closeTab',{id:extraNormal});
    const staleHistory = snapshot().historyRevision;
    await load('/remove-a',true); await load('/remove-b',true); await load('/back',true);
    await assert.rejects(dispatch('removeHistory',{indices:[0],revision:staleHistory}),/已更新/);
    await shortcut('h');
    await typeDraft('[data-testid="library-query"]','/remove-');
    await wait(`document.querySelectorAll('.collection-item').length===2 && document.querySelector('.library-day')`);
    await click('[data-testid="history-select"]');
    await wait(`document.querySelectorAll('.library-check input:checked').length===2`);
    await click('[data-testid="history-remove"]');
    await wait(`document.querySelector('.library-prompt')`);
    for (const width of [395,627,820,1430]) {
      window.setContentSize(width,900);
      await layout('library-history',width);
    }
    const keep = snapshot().history.filter(r=>!r.url.includes('/remove-'));
    assert.equal(snapshot().history.length,keep.length+2,'prompt is non-destructive');
    await click('[data-testid="library-confirm"]');
    await wait(`!document.querySelector('.collection-item') && document.querySelector('.library-message')`);
    assert.deepEqual(snapshot().history,keep);
    assert.deepEqual(JSON.parse(fs.readFileSync(dataPath('history.json'),'utf8')),keep);
    await click('[aria-label="返回浏览"]');
    await waitForPage(normal);
    await click('[data-testid="open-privacy"]');
    console.log('MICA_ADBLOCK_OK blocked=server-zero allow=server-one off=server-one reset=true');
    for (const width of [395,627,820,1430]) {
      window.setContentSize(width,900);
      await layout('privacy-panel',width);
    }
    const prior = JSON.stringify(snapshot().history);
    await click('[data-testid="privacy-start"]');
    await wait(`document.querySelector('[data-testid="private-home"]')`);
    for (const width of [1430,820,627,395]) {
      window.setContentSize(width,900);
      await layout('private-home',width);
    }
    console.log('MICA_PRIVACY_LAYOUT_OK panels=2 widths=395,627,820,1430');
    const originalGroup = privateSession();
    await enterAddress('资料');
    assert.equal(await evaluate(`!!document.querySelector('.address-menu')`),false,'no normal suggestions while private');
    await key('Escape');
    await shortcut('h');
    await wait(`document.querySelector('[data-testid="library-history"]')`);
    assert.equal(await evaluate(`!!document.querySelector('.library-check,[data-testid="history-clear"],.collection-item .icon-btn')`),false);
    await click('[aria-label="返回浏览"]');
    console.log('MICA_LIBRARY_OK local=only tab=switched draft=isolated folder=persisted history=filtered-delete stale=rejected widths=395,627,820,1430');
    await typeDraft('.address-bar input','private-draft-address');
    await typeDraft('.private-home input','private-draft-search');
    await click('[aria-label="刷新"]');
    await wait('document.querySelector(".toast")');
    await click('[aria-label="连接与订阅"]');
    await typeDraft('.settings-card form input[maxlength="60"]','private-draft-name');
    await typeDraft('.settings-card form input[type="url"]','https://private-draft.example/');
    await typeDraft('.settings-card form textarea','private-draft-config');
    await click('.tab-row:not(.private-tab) [role="tab"]');
    await wait(`!document.querySelector('.private-badge,.panel-page') && document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    assert.equal(activeTab().id,regular);
    await waitForPage(normal);
    assert.equal(await evaluate(`!!document.querySelector('.toast')`),false,'old toast did not follow the private tab');
    await click('[aria-label="连接与订阅"]');
    await wait(`document.querySelector('.settings-card form textarea')`);
    assert.deepEqual(await evaluate(`[...document.querySelectorAll('.settings-card form input,.settings-card form textarea')].map(el=>el.value)`),['我的订阅','','']);
    await click('.private-tab [role="tab"]');
    await wait(`document.querySelector('.private-home input')?.value==='' && document.querySelector('.address-bar input')?.value===''`);
    console.log('MICA_PRIVATE_DRAFTS_OK normal=clean private=clean panel=switch-confirmed');
    assert.notEqual(originalGroup,partition);
    assert.equal(originalGroup.isPersistent(),false);
    assert.equal(originalGroup.storagePath,null);
    const first = await load('/private-one',true);
    assert.equal(first.session,originalGroup);
    assert.equal(await first.executeJavaScript(`document.cookie+':'+(localStorage.test||'')`),':');
    await first.executeJavaScript(`localStorage.test='private'; document.cookie='fixture=private; path=/'`);
    const firstId = activeTab().id;
    await assert.rejects(dispatch('bookmark'),/无痕/);
    await assert.rejects(dispatch('download',{url:origin+'/private-file'}),/无痕/);
    await assert.rejects(dispatch('setAdBlock',policy),/无痕/);
    await wait(`document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/private-one')}`);
    await click('[data-testid="open-privacy"]');
    await click('[data-testid="allow-site"]');
    await wait(`document.querySelector('[data-testid="allow-site"]')?.textContent==='恢复拦截'`);
    await click('[aria-label="返回浏览"]');
    await load('/private-paused',false);
    await dispatch('newTab');
    assert.equal(activeTab().isPrivate,true);
    const second = await load('/private-two',true);
    assert.equal(await second.executeJavaScript(`document.cookie+':'+localStorage.test`),'fixture=private:private');
    await second.executeJavaScript(`window.open('/private-popup', '_blank'); true`);
    await wait(`document.querySelectorAll('.private-tab').length===3`);
    const popup = activeTab();
    assert.equal(popup.isPrivate, true);
    assert.equal(popup.view.webContents.session, originalGroup);
    assert.equal(new URL(popup.url).pathname, '/private-popup');
    await dispatch('closeTab',{id:popup.id});
    assert.equal(JSON.stringify(snapshot().history),prior);
    const readSession = () => JSON.parse(fs.readFileSync(dataPath('session.json'),'utf8'));
    assert.deepEqual(readSession().tabs.map(t => t.id),[regular]);
    assert.equal(readSession().activeId, regular);
    assert.equal(fs.readFileSync(dataPath('adblock.json'),'utf8').includes(site),false);
    await dispatch('closeTab',{id:firstId});
    assert.equal(privateSession(),originalGroup);
    await click('[data-testid="open-privacy"]');
    await click('[data-testid="privacy-end-prompt"]');
    await click('[data-testid="privacy-end"]');
    await wait(`!document.querySelector('.private-tab,.private-badge,.privacy-panel') && document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    assert.equal(privateSession(),undefined);
    assert.equal(activeTab().id,regular);
    await waitForPage(normal);
    await assert.rejects(dispatch('navigate',{tabId:firstId,input:origin+'/stale'}),/标签页/);
    const retired = cleanup();
    await dispatch('newTab',{isPrivate:true});
    assert.notEqual(privateSession(),originalGroup);
    assert.equal(await retired, true, 'all retired-session cleanup calls completed');
    assert.equal((await originalGroup.cookies.get({url:origin})).length, 0);
    const fresh = await load('/private-fresh',true);
    assert.equal(await fresh.executeJavaScript(`document.cookie+':'+(localStorage.test||'')`),':');
    await dispatch('closeTab',{id:activeTab().id});
    assert.equal(await normal.executeJavaScript(`document.cookie+':'+localStorage.test`),'fixture=normal:normal');
    assert.equal(JSON.stringify(snapshot().history),prior);
    await dispatch('newTab',{isPrivate:true});
    const beforeEnd = activeTab().id;
    await dispatch('closeTab',{id:regular});
    assert.deepEqual(readSession().tabs,[]);
    assert.equal(readSession().activeId,'');
    await dispatch('closeTab',{id:beforeEnd});
    assert.equal(!!activeTab().isPrivate,false);
    assert.equal(activeTab().url,'mica://newtab');
    assert.equal(snapshot().tabs.length,1);
    await wait(`document.querySelector('[aria-label="搜索世界"]')?.value===''`);
    // A refused new tab must not discard an unsaved rules editor.
    const extra = [];
    while (snapshot().tabs.length < 40) extra.push(await dispatch('newTab'));
    await wait(`document.querySelectorAll('.tab-row').length===40`);
    await click('[data-testid="open-privacy"]');
    await typeDraft('[aria-label="自定义拦截"]','draft.example');
    await click('.new-tab:not(.private-new)');
    await wait(`document.querySelector('.toast')?.textContent.includes('40')`);
    assert.equal(await evaluate(`document.querySelector('[aria-label="自定义拦截"]')?.value`),'draft.example');
    await click('[aria-label="返回浏览"]');
    for (const id of extra.reverse()) await dispatch('closeTab',{id});
    assert.equal(snapshot().tabs.length,1);
    console.log('MICA_PRIVATE_PANEL_OK close=confirmed failed-new-tab=draft-preserved');
    for (const file of ['session.json','history.json','browser.json','downloads.json','adblock.json']) {
      if (fs.existsSync(dataPath(file))) assert.doesNotMatch(fs.readFileSync(dataPath(file),'utf8'),/private-(one|two|paused|fresh|file|draft|popup)/);
    }
    console.log('MICA_PRIVACY_OK isolated=memory storage=rotated normal=preserved history=clean session=clean');
  } finally {
    server.close(); server.closeAllConnections();
  }
}
module.exports = { run };
