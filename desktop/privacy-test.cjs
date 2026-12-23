// Opt-in offline acceptance test. main.cjs allocates a disposable userData path first.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const { once } = require('node:events');

async function run({ dispatch, activeTab, snapshot, partition, window, dataPath, privateSession, cleanup }) {
  const chrome = window.webContents;
  const evaluate = expression => chrome.executeJavaScript(expression);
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
      const boxes = document.querySelectorAll('.app,.toolbar,.address-bar,.main-shell,.panel-page,.privacy-card,.privacy-panel,.private-home,.hero-search');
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
    await click('[data-testid="open-privacy"]');
    console.log('MICA_ADBLOCK_OK blocked=server-zero allow=server-one off=server-one reset=true');
    window.setMinimumSize(340,500);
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
