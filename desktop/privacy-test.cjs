// Opt-in offline acceptance test. main.cjs allocates a disposable userData path first.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const http = require('node:http');
const { once } = require('node:events');

async function run({ dispatch, activeTab, snapshot, partition, window, dataPath, privateSession, cleanup, dialog }) {
  const chrome = window.webContents;
  const nativeMenu = require('./test-native-menu.cjs').observe(require('electron').Menu);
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
    if (!ok) {
      const diag = await evaluate(`JSON.stringify({w:innerWidth,h:innerHeight,cls:document.querySelector('.app')?.className,start:document.querySelector('[data-testid="start-page"]')?.dataset, ls:localStorage.getItem('mica.start.v1')?.slice(0,120), err:document.querySelector('.start-error')?.textContent,editor:!!document.querySelector('[data-testid="start-editor"]'),panels:[...document.querySelectorAll('.panel-page,.drawer-scrim,.sidebar.open')].map(e=>e.className)})`).catch(e => String(e));
      throw new Error(`Privacy UI timed out: ${expression} tab=${activeTab()?.url} diag=${diag}`);
    }
  };
  const click = async selector => {
    if (nativeMenu.choose(selector)) return;
    await wait(`document.querySelector('${selector}')`);
    await evaluate(`document.querySelector('${selector}').click()`);
  };
  // A DOM click alone also activates hidden or off-screen buttons.
  const hit = `el => {
    if (!el || el.disabled || !el.checkVisibility({opacityProperty:true,visibilityProperty:true})) return false;
    const r = el.getBoundingClientRect();
    return r.width>0 && r.height>0 && r.left>=0 && r.top>=0 && r.right<=innerWidth && r.bottom<=innerHeight
      && el.contains(document.elementFromPoint(r.left+r.width/2,r.top+r.height/2));
  }`;
  const clickVisible = async selector => {
    if (nativeMenu.choose(selector)) return;
    await wait(`(${hit})(document.querySelector('${selector}'))`);
    await click(selector);
  };
  const openMore = async () => {
    if (!(await evaluate(`!!document.querySelector('[data-testid="more-menu"]')`)))
      await click('[data-testid="more-menu-button"]');
    for (let count = 0; count < 100; count++) {
      if (nativeMenu.get() || await evaluate(`!!document.querySelector('[data-testid="more-menu"]')`)) return;
      await new Promise(resolve => setTimeout(resolve,30));
    }
    throw new Error('More menu did not open');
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
  const minimum = window.getMinimumSize();
  if (process.platform === 'win32') assert.deepEqual(minimum,[632,560], 'Windows snap minimum');
  // Only the synthetic phone-sized cases may bypass the real window minimum.
  const resize = async (width, height = 900) => {
    const synthetic = width < minimum[0] || height < minimum[1];
    if (synthetic) window.setMinimumSize(Math.min(width, 320), Math.min(height, 500));
    try { window.setContentBounds({ x: 40, y: 40, width, height }); }
    finally { if (synthetic) window.setMinimumSize(...minimum); }
    await wait(`Math.abs(innerWidth-${width})<=3`);
  };
  const layout = async (panel, width) => {
    // Frameless Win32 sizing at 125% DPI rounds the client edge by 1–2 CSS px.
    await wait(`document.querySelector('[data-testid="${panel}"]') && Math.abs(innerWidth-${width})<=3`);
    const overflow = await evaluate(`new Promise(resolve => requestAnimationFrame(()=>requestAnimationFrame(()=>{
      const boxes = document.querySelectorAll('.app,.toolbar,.address-bar,.main-shell,.panel-page,.privacy-card,.privacy-panel,.private-home,.hero-search,.address-menu,.library,.library-edit,.library-filter,.collection-list,.collection-item,.library-summary,.library-prompt,.tab-overview,.tab-card,.tw-card-tools,.page-find,.page-tools,.tool-card,.tool-qr,.tw-header,.reader,.reader-actions,.site-controls,[data-testid="start-page"],[data-testid="start-editor"],.quick-links,.quick-link,.backup-settings,.backup-categories,.backup-step-actions');
      resolve([...boxes].filter(el=>el.scrollWidth>el.clientWidth+1 || el.getBoundingClientRect().right>innerWidth+1).map(el=>el.className));
    })))`);
    assert.deepEqual(overflow, [], `${panel} overflows ${width}px: ${overflow.join(',')}`);
  };
  if (chrome.isLoadingMainFrame()) await once(chrome,'did-finish-load');
  await wait('document.querySelector(".app")');
  const regular = activeTab().id;
  const site = 'news.localhost', ad = 'ads.localhost';
  let hits = 0, slowHits = 0, slowRes = null;
  const server = http.createServer((req,res) => {
    res.setHeader('Cache-Control','no-store');
    if (req.url === '/slow') {
      slowHits++; slowRes = res;
      res.writeHead(200, {'Content-Type':'text/html; charset=utf-8'});
      res.write('<!doctype html><meta charset=utf-8><title>Slow fixture</title><p>stream started');
      return;
    }
    if (req.url === '/unit.js') {
      hits++;
      res.setHeader('Content-Type','text/javascript');
      return res.end('window.unitLoaded = true;');
    }
    if (req.url === '/favicon.ico') {
      res.setHeader('Content-Type','image/png');
      return res.end(Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=', 'base64'));
    }
    res.setHeader('Content-Type','text/html; charset=utf-8');
    res.end(`<!doctype html><title>Local fixture</title><link rel="icon" href="/favicon.ico"><script src="http://cdn.${ad}:${server.address().port}/unit.js"></script><body>Local only<article><h1>离线阅读样文</h1><p>Orbit one. Orbit two. Orbit three.</p><p>Silent reading in Mica. This passage spans more than sixty characters for the local reader.</p><p>&lt;button&gt;Not markup&lt;/button&gt;</p><aside>sidebar-text</aside><p hidden>hidden-text</p><form>excluded-input</form><p contenteditable>draft-text</p></article></body>`);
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

    const picture = dataPath('start-test.png');
    fs.writeFileSync(picture, Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64'));
    const nativeOpen = dialog.showOpenDialog;
    try {
      dialog.showOpenDialog = async () => ({canceled:false,filePaths:[picture]});
      await click('[data-testid="start-customize"]');
      await click('[data-testid="start-layout-compact"]');
      await click('[data-testid="start-wallpaper-dusk"]');
      await click('[data-testid="start-add"]');
      await typeDraft('[data-testid="start-name"]','本机站点');
      await typeDraft('[data-testid="start-url"]',origin+'/article');
      await click('[data-testid="start-apply"]');
      await click('[data-testid="start-up-4"]');
      for (const width of [395,627,820,940,1430]) {
        await resize(width);
        await layout('start-editor',width);
      }
      await click('[data-testid="start-save"]');
      await wait(`document.querySelector('[data-testid="start-page"][data-layout="compact"][data-wallpaper="dusk"]') && document.querySelector('[data-testid="start-link-3"]')?.textContent.includes('本机站点')`);
      await click('[data-testid="start-customize"]');
      await click('[data-testid="start-remove-3"]');
      await click('[data-testid="start-cancel"]');
      await wait(`!document.querySelector('[data-testid="start-editor"]') && document.querySelector('[data-testid="start-link-3"]')?.textContent.includes('本机站点')`);
      await click('[data-testid="start-customize"]');
      await click('[data-testid="start-pick-wallpaper"]');
      await wait(`document.querySelector('[data-testid="start-editor"] img[src^="data:image/jpeg"]')`);
      await click('[data-testid="start-save"]');
      await wait(`document.querySelector('[data-testid="start-page"][data-wallpaper="custom"]')`);
      const savedHome = await evaluate(`localStorage.getItem('mica.start.'+'v1')`);
      assert.match(savedHome,/data:image\/jpeg;base64,/);
      assert.doesNotMatch(savedHome,/start-test\.png/);
      for (const width of [minimum[0],760,820,940,1430]) {
        await resize(width);
        await layout('start-page',width);
      }
      await click('[data-testid="start-customize"]');
      await click('[data-testid="start-reset"]');
      await click('[data-testid="start-reset-confirm"]');
      await click('[data-testid="start-save"]');
      await wait(`document.querySelector('[data-testid="start-page"][data-layout="standard"][data-wallpaper="mountain"]')`);
    } finally { dialog.showOpenDialog = nativeOpen; }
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
    const key = code => evaluate(`document.querySelector('.address-bar input').dispatchEvent(new KeyboardEvent('keydown',{key:${JSON.stringify(code)},bubbles:true,cancelable:true}))`);
    const enterAddress = async text => {
      await evaluate(`document.querySelector('.address-bar input').focus()`);
      await typeDraft('.address-bar input', text);
    };
    const shortcut = async (key,shiftKey=false) => evaluate(`window.dispatchEvent(new KeyboardEvent('keydown',{key:${JSON.stringify(key)},ctrlKey:true,shiftKey:${shiftKey},cancelable:true}))`);
    await waitForPage(normal);
    await wait(`document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    await wait(`document.querySelector('.tab-row.active .tab-icon img')?.src.startsWith('data:image/png;base64,')`);
    // Exercise the full toolbar on a loaded page, before any synthetic phone-sized passes here.
    const winWidths = [632,636,640,760,800,820,821,1050,1280];
    for (const width of winWidths) {
      await resize(width,width===632 ? 560 : 900);
      await layout('more-menu-button',width);
      const checks = await evaluate(`(() => {
        const visible = ${hit};
        const controls = [...document.querySelectorAll('.window-controls button')];
        const address = document.querySelector('.address-bar input');
        const boxes = [...controls,address].map(el=>el.getBoundingClientRect());
        return {
          controls: controls.length===3 && controls.every(visible),
          separate: boxes.every((a,i)=>boxes.slice(i+1).every(b=>a.right<=b.left || b.right<=a.left || a.bottom<=b.top || b.bottom<=a.top)),
          editable: visible(address) && !address.readOnly,
          navigation: visible(document.querySelector(innerWidth<=820 ? '.mobile-menu' : '.sidebar-toggle')),
          desktop: !document.querySelector('.mobile-bottom'),
          fits: document.documentElement.scrollWidth<=innerWidth && [...document.querySelectorAll('.window-controls,.toolbar-actions')].every(el=>el.scrollWidth<=el.clientWidth+1),
          detail: { innerWidth, controls: controls.map(el => { const r=el.getBoundingClientRect(); const at=document.elementFromPoint(r.left+r.width/2,r.top+r.height/2); return { label: el.getAttribute('aria-label'), left: Math.round(r.left), right: Math.round(r.right), top: Math.round(r.top), bottom: Math.round(r.bottom), hit: at?.closest('button')?.getAttribute('aria-label') || at?.className || null }; }) }
        };
      })()`);
      for (const [name,ok] of Object.entries(checks)) assert.ok(ok, `Windows toolbar ${width}px: ${name} ${JSON.stringify(checks.detail)}`);
      await enterAddress(`layout-${width}`);
      await wait(`document.activeElement===document.querySelector('.address-bar input')`);
      await key('Escape');
      await wait(`document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    }
    console.log(`MICA_WINDOWS_TOOLBAR_OK controls=3 address=editable bottom=hidden widths=${winWidths.join(',')}`);
    await openMore();
    assert.ok(nativeMenu.get(), 'Loaded page must use a native menu');
    assert.deepEqual(nativeMenu.get().items.map(item => item.label), ['连接与订阅','下载中心','页面工具','偏好设置']);
    assert.ok(window.contentView.children.some(view => view.webContents === normal), 'More detached the page');
    nativeMenu.get().closePopup();
    await wait(`document.querySelector('[data-testid="more-menu-button"]')?.getAttribute('aria-expanded')==='false'`);
    console.log('MICA_MORE_MENU_OK items=4 native=true page=attached focus=restored');
    // Isolated tab so stopping a slow stream never perturbs the /back reader fixture.
    const stopTabId = await dispatch('newTab', {isPrivate: false});
    const stopTab = activeTab();
    void dispatch('navigate', {input: origin + '/slow'}).catch(() => {});
    await wait(`document.querySelector('.reload-button')?.getAttribute('aria-label')==='停止加载'`);
    await clickVisible('.reload-button');
    await wait(`document.querySelector('.reload-button')?.getAttribute('aria-label')==='刷新'`);
    assert.equal(stopTab.loading, false);
    assert.equal(slowHits, 1, 'stopping a loading page must not issue a new navigation');
    assert.ok(stopTab.url.endsWith('/slow'), 'stopped page URL is kept');
    if (slowRes) { slowRes.destroy(); slowRes = null; }
    await dispatch('closeTab', {id: stopTabId});
    await dispatch('switchTab', {id: regular});
    await waitForPage(normal);
    console.log('MICA_STOP_LOADING_OK button=real-stop reloads=0 loading=false');
    await resize(1430,900);
    await wait('Math.abs(innerWidth-1430)<=3');
    await click('[data-testid="sidebar-toggle"]');
    await wait(`document.querySelector('.app').classList.contains('sidebar-off') && document.querySelector('.sidebar').offsetWidth===64`);
    const rail = await evaluate(`(() => { const label=document.querySelector('.sidebar .nav-label'); return { labelWidth: Math.round(label.getBoundingClientRect().width), search: getComputedStyle(document.querySelector('.tw-search')).display, brandText: getComputedStyle(document.querySelector('.brand > span:nth-child(2)')).display }; })()`);
    assert.ok(rail.labelWidth<=1 && rail.search==='none' && rail.brandText==='none', `collapsed sidebar keeps an icon rail: ${JSON.stringify(rail)}`);
    await resize(632,560);
    const settingsButton = '.sidebar button[title="设置"]';
    await evaluate(`document.querySelector('.mobile-menu').focus(); document.querySelector('${settingsButton}').focus()`);
    assert.ok(await evaluate(`document.activeElement.matches('.mobile-menu')`),'a closed drawer must not take focus');
    await clickVisible('.mobile-menu');
    const noMatch = '短窗无结果'.repeat(24);
    await typeDraft('[data-testid="tab-search"]',noMatch);
    await wait(`document.querySelector('[data-testid="tab-search-empty"]')`);
    await wait(`(${hit})(document.querySelector('[data-testid="sidebar-connection"]'))`);
    await clickVisible('.tw-empty button');
    await wait(`!document.querySelector('.tw-empty') && document.querySelector('[data-testid="tab-search"]').value===''`);
    await typeDraft('[data-testid="tab-search"]',noMatch);
    await wait(`(${hit})(document.querySelector('${settingsButton}'))`);
    await evaluate(`document.querySelector('${settingsButton}').focus()`);
    await clickVisible(settingsButton);
    await wait(`document.querySelector('[data-testid="settings-home"]') && !document.querySelector('.sidebar.open')`);
    await clickVisible('[aria-label="返回浏览"]');
    await wait(`document.activeElement.matches('.mobile-menu')`);
    await waitForPage(normal);
    await resize(1430);
    await wait(`document.querySelector('.sidebar').offsetWidth===64 && document.querySelector('.sidebar-resize').getAttribute('aria-valuemax')==='368'`);
    await wait(`!document.querySelector('.tw-empty') && document.querySelector('.tw-list .tab-row.active')`);
    await clickVisible('[data-testid="sidebar-toggle"]');
    await wait(`document.querySelector('.sidebar').offsetWidth===244 && document.querySelector('.sidebar-resize').offsetWidth>0`);
    await wait(`document.querySelector('.tw-empty') && document.querySelector('[data-testid="tab-search"]').value===${JSON.stringify(noMatch)}`);
    await clickVisible('[data-testid="tab-search-clear"]');
    console.log('MICA_SIDEBAR_RAIL_OK width=64 labels=hidden filter=suspended drawer=focus-restored');
    await evaluate(`document.querySelector('[data-testid="sidebar-width"]').dispatchEvent(new KeyboardEvent('keydown',{key:'ArrowRight',bubbles:true}))`);
    await wait(`document.querySelector('.sidebar').offsetWidth===252`);
    await evaluate(`document.querySelector('[data-testid="sidebar-width"]').dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',bubbles:true}))`);
    await wait(`document.querySelector('.sidebar').offsetWidth===244`);
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await wait(`document.querySelector('[data-testid="open-translate"]')?.disabled`);
    await click('[data-testid="open-reader"]');
    await wait(`document.querySelector('.reader h1')?.textContent==='离线阅读样文'`);
    const text = await evaluate(`document.querySelector('.reader article').innerText`);
    assert.match(text,/Silent reading/);
    assert.match(text,/<button>Not markup<\/button>/);
    assert.doesNotMatch(text,/sidebar-text|hidden-text|draft-text|excluded-input/);
    assert.equal(await evaluate(`document.querySelectorAll('.reader article p button').length`),0);
    await click('[data-testid="reader-plus"]');
    await wait(`document.querySelector('[data-testid="reader-size"]')?.textContent==='20px'`);
    for (const width of [395,627,820,940,1430]) {
      await resize(width,900);
      await layout('reader',width);
      assert.equal(window.contentView.children.length,0);
    }
    await click('[data-testid="reader-exit"]');
    await waitForPage(normal);
    assert.equal(normal.getURL(),origin+'/back');
    assert.doesNotMatch(await evaluate('JSON.stringify(localStorage)'),/Silent reading|离线阅读样文/);
    assert.ok(snapshot().history.some(row => row.title === 'Local fixture' && row.url === origin+'/back'));
    await click('[aria-label="收藏此页面"]');
    await wait(`document.querySelector('[aria-label="已收藏"]')`);
    await shortcut('O',true);
    await click('[data-testid="bookmark-menu"]');
    await click('[data-testid="bookmark-row-edit"]');
    await typeDraft('.library-edit input[maxlength="160"]','Reading list 资料');
    await typeDraft('.library-edit input[maxlength="40"]','课外阅读');
    for (const width of [395,627,820,1430]) {
      await resize(width,900);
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
      await evaluate(`(()=>{const b=[...document.querySelectorAll('.folder-chips button')].find(x=>x.textContent.trim()==='Testing');if(!b)throw new Error('folder chip missing');b.click();return true})()`);
      await wait(`document.querySelectorAll('.collection-item').length===1 && document.querySelector('.collection-item strong')?.textContent==='Fixture only'`);
    } finally { dialog.showOpenDialog=showOpenDialog; dialog.showSaveDialog=showSaveDialog; }
    console.log('MICA_LIBRARY_BACKUP_OK preview=confirmed duplicate=skipped invalid=skipped picker=stub');
    await click('[aria-label="返回浏览"]');
    await waitForPage(normal);
    // Only replace the OS pickers. The settings UI must receive real IPC receipts.
    const plainFile = dataPath('settings-fixture.json');
    const beforeBackup = JSON.stringify(snapshot().bookmarks);
    const backupClick = async id => {
      const selector = `[data-testid="backup-${id}"]`;
      await wait(`document.querySelector('${selector}')`);
      await evaluate(`document.querySelector('${selector}').scrollIntoView({block:'center',behavior:'instant'})`);
      await clickVisible(selector);
    };
    try {
      dialog.showSaveDialog = async () => ({canceled:false,filePath:plainFile});
      dialog.showOpenDialog = async () => ({canceled:false,filePaths:[plainFile]});
      await resize(636,678);
      await openMore();
      await clickVisible('[data-testid="more-settings"]');
      await wait(`document.querySelector('[data-testid="settings-home"]')`);
      await evaluate(`document.querySelector('[data-testid="settings-group-migration"]').scrollIntoView({block:'center',behavior:'instant'})`);
      await clickVisible('[data-testid="settings-group-migration"]');
      await wait(`document.querySelector('[data-testid="backup-settings"]')`);
      await backupClick('export-plain');
      await wait(`document.querySelector('[data-testid="backup-message"]')?.textContent.includes('已导出')`);
      const plain = JSON.parse(fs.readFileSync(plainFile,'utf8'));
      assert.equal(plain.bookmarks.length,2);
      assert.ok(!plain.credentials?.length);
      await backupClick('import-pick');
      await wait(`document.querySelector('[data-testid="backup-preview-result"]')`);
      await layout('backup-preview-result',636);
      await evaluate(`(() => {
        for (const label of document.querySelectorAll('.backup-categories label')) {
          const box = label.querySelector('input');
          if (box.checked !== label.textContent.includes('我的收藏')) box.click();
        }
      })()`);
      await wait(`document.querySelectorAll('.backup-categories input:checked').length===1 && document.querySelector('.backup-categories input:checked').closest('label').textContent.includes('我的收藏')`);
      await backupClick('apply');
      await wait(`!document.querySelector('[data-testid="backup-preview-result"]') && document.querySelector('[data-testid="backup-receipt-title"]')?.textContent==='导入完成' && document.querySelector('[data-testid="backup-receipt-bookmarks"]')?.dataset.ok==='true' && /新增 0.*重复 2/.test(document.querySelector('[data-testid="backup-receipt-bookmarks"]')?.textContent)`);
      await backupClick('done');
      assert.ok(JSON.stringify(snapshot().bookmarks)===beforeBackup,'duplicate merge changed bookmarks');
    } finally {
      dialog.showOpenDialog = showOpenDialog; dialog.showSaveDialog = showSaveDialog;
      if (await evaluate(`!!document.querySelector('[data-testid="backup-settings"]')`)) await click('[aria-label="返回浏览"]');
    }
    await waitForPage(normal);
    console.log('MICA_SETTINGS_BACKUP_OK plain=exported preview=confirmed duplicate=skipped picker=stub');
    const beforeMatches = hits;
    await enterAddress('资料');
    await wait(`document.querySelector('[data-source="bookmark"]')`);
    for (const width of [395,627,820,1430]) {
      await resize(width,900);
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
      await resize(width,900);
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
    // Exercise the actual Chromium find session, not the browser's UI document.
    await shortcut('f');
    await typeDraft('[data-testid="find-query"]', 'Orbit');
    const countIs = text => wait(`document.querySelector('[data-testid="find-count"]')?.textContent===${JSON.stringify(text)}`);
    await countIs('1 / 3');
    await click('[aria-label="下一个匹配"]');
    await countIs('2 / 3');
    await click('[aria-label="上一个匹配"]');
    await countIs('1 / 3');
    await typeDraft('[data-testid="find-query"]', 'not-on-this-page');
    await countIs('未找到');
    for (const width of [395,627,820,1430]) {
      await resize(width,900);
      await layout('find-bar',width);
      await waitForPage(normal);
      const bottom = await evaluate(`document.querySelector('.page-find').getBoundingClientRect().bottom`);
      assert.ok(window.contentView.children[0].getBounds().y >= Math.floor(bottom),'native view covers find bar');
    }
    await click('[aria-label="关闭查找"]');
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await click('[data-testid="zoom-in"]');
    await wait(`document.querySelector('[data-testid="zoom-reset"]')?.textContent==='110%'`);
    assert.ok(Math.abs(normal.getZoomFactor()-1.1)<0.001);
    assert.deepEqual(JSON.parse(fs.readFileSync(dataPath('site-zoom.json'),'utf8')),[[site,110]]);
    await click('[data-testid="toggle-qr"]');
    await wait(`document.querySelector('[data-testid="link-qr"] svg path')`);
    assert.equal(await evaluate(`document.querySelector('.tool-link').textContent`),origin+'/back');
    for (const width of [395,627,820,1430]) {
      await resize(width,900);
      await layout('page-tools',width);
      assert.equal(window.contentView.children.length,0,'page tools cover the website');
    }
    await click('[data-testid="open-find"]');
    await wait(`document.querySelector('[data-testid="find-query"]')?.value===''`);
    await waitForPage(normal);
    const firstExtra = await dispatch('newTab');
    const secondExtra = await dispatch('newTab');
    const extraView = await load('/cards',true);
    await waitForPage(extraView);
    assert.ok(Math.abs(extraView.getZoomFactor()-1.1)<0.001, 'same site restores zoom');
    await wait(`!document.querySelector('.page-find') && document.querySelectorAll('.tab-row').length===3`);
    await evaluate(`(()=>{
      const rows=document.querySelectorAll('.tab-row'),dataTransfer=new DataTransfer();
      const move=(row,type)=>row.dispatchEvent(new DragEvent(type,{dataTransfer,bubbles:true,cancelable:true}));
      move(rows[2],'dragstart');move(rows[1],'dragover');move(rows[1],'drop');move(rows[2],'dragend');
    })()`);
    await wait(`document.querySelectorAll('.tab-row')[1]?.dataset.tabId===${JSON.stringify(secondExtra)}`);
    assert.deepEqual(snapshot().tabs.map(t=>t.id),[regular,secondExtra,firstExtra]);
    await resize(760,900);
    await wait('Math.abs(innerWidth-760)<=3');
    await clickVisible('.mobile-menu');
    // Sidebar tab search in the drawer: filters rows, reports count, clears back.
    await typeDraft('[data-testid="tab-search"]','no-such-tab');
    await wait(`document.querySelector('[data-testid="tab-search-empty"]') && document.querySelectorAll('.tab-row').length===0`);
    await click('[data-testid="tab-search-clear"]');
    await wait(`document.querySelectorAll('.tab-row').length===3 && !document.querySelector('[data-testid="tab-search-empty"]') && document.querySelector('[data-testid="tab-search"]')?.value===''`);
    await typeDraft('[data-testid="tab-search"]','Local');
    await wait(`document.querySelectorAll('.tab-row').length===2 && document.querySelector('[data-testid="tab-count"]')?.textContent==='2/3'`);
    await click('[data-testid="tab-search-clear"]');
    await wait(`document.querySelector('[data-testid="tab-search"]')?.value==='' && document.querySelectorAll('.tab-row').length===3`);
    console.log('MICA_TAB_SEARCH_OK filter=title empty=state clear=restored');
    await clickVisible('[data-testid="open-tab-overview"]');
    await layout('tab-overview',760);
    console.log('MICA_WINDOWS_OVERVIEW_OK width=760 entry=menu-sidebar');
    const minimal = await evaluate(`({checks:document.querySelectorAll('.tw-check').length, tools:document.querySelectorAll('.tw-card-tools').length, close:document.querySelectorAll('[data-testid="tab-close"]').length})`);
    assert.deepEqual(minimal, {checks:0, tools:0, close:3}, 'overview cards stay minimal before organize mode');
    await click('[data-testid="tab-organize-toggle"]');
    await wait(`document.querySelector('[data-testid="tab-organize-bar"]') && document.querySelectorAll('.tw-check').length===3`);
    await click('.tab-card[data-active="true"] [data-testid="tab-move-next"]');
    await wait(`document.querySelectorAll('.tab-card')[2]?.dataset.active==='true'`);
    await click('.tab-card[data-active="true"] [data-testid="tab-pin"]');
    await wait(`document.querySelector('.tab-card')?.dataset.pinned==='true'`);
    await click('.tab-card[data-active="true"] .tw-check');
    await wait(`document.querySelector('[data-testid="tab-selected-count"]')?.textContent==='已选 1 页'`);
    await click('.tab-card[data-active="true"] .tw-check');
    await wait(`document.querySelector('[data-testid="tab-selected-count"]')?.textContent==='已选 0 页'`);
    console.log('MICA_TAB_ORGANIZE_OK mode=toggle select=count minimal-cards=true');
    assert.equal(activeTab().id,secondExtra);
    assert.equal(activeTab().view.webContents,extraView);
    assert.equal(JSON.parse(fs.readFileSync(dataPath('session.json'),'utf8')).tabs[0].id,secondExtra);
    for (const width of [395,627,820,940,1430]) {
      await resize(width,900);
      await dispatch('settings',{theme:width===395||width===940?'dark':'light'});
      await layout('tab-overview',width);
    }
    await dispatch('settings',{theme:'system'});
    await click('.tab-card[data-pinned="true"] [data-testid="tab-close"]');
    await wait(`!document.querySelector('[data-testid="overview-reopen-tab"]').disabled`);
    await shortcut('T',true);
    await wait(`!document.querySelector('.tab-overview') && document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/cards')} && !document.querySelector('.nav-buttons .spin')`);
    const reopened = activeTab();
    assert.notEqual(reopened.id,secondExtra);
    assert.equal(reopened.pinned,true);
    assert.equal(reopened.url,origin+'/cards');
    await waitForPage(reopened.view.webContents);
    await dispatch('closeTab',{id:reopened.id});
    await dispatch('closeTab',{id:firstExtra});
    await waitForPage(normal);
    await wait(`document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    await click('[data-testid="open-privacy"]');
    console.log('MICA_ADBLOCK_OK blocked=server-zero allow=server-one off=server-one reset=true');
    for (const width of [395,627,820,1430]) {
      await resize(width,900);
      await layout('privacy-panel',width);
    }
    const prior = JSON.stringify(snapshot().history);
    await click('[data-testid="privacy-start"]');
    await wait(`document.querySelector('[data-testid="private-home"]')`);
    for (const width of [1430,820,627,395]) {
      await resize(width,900);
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
    await resize(1280,900);
    await wait('Math.abs(innerWidth-1280)<=3');
    await typeDraft('.address-bar input','private-draft-address');
    await typeDraft('.private-home input','private-draft-search');
    await click('[aria-label="刷新"]');
    await wait('document.querySelector(".toast")');
    await openMore();
    await click('[data-testid="more-proxy"]');
    // B4：没有订阅时，导入表单收在「导入订阅」按钮后面；先展开再填写草稿。
    await click('[data-testid="proxy-import-toggle"]');
    await wait(`document.querySelector('[data-testid="proxy-import-toggle"]')?.getAttribute('aria-expanded')==='true'`);
    await typeDraft('.settings-card form input[maxlength="60"]','private-draft-name');
    await typeDraft('.settings-card form input[type="url"]','https://private-draft.example/');
    await click('[data-testid="subscription-paste"]');
    await typeDraft('.settings-card form textarea','private-draft-config');
    await typeDraft('[data-testid="subscription-secret"]','private-draft-password');
    await click('.tab-row:not(.private-tab) [role="tab"]');
    await wait(`!document.querySelector('.private-badge,.panel-page') && document.querySelector('.address-bar input')?.value===${JSON.stringify(origin+'/back')}`);
    assert.equal(activeTab().id,regular);
    await waitForPage(normal);
    assert.equal(await evaluate(`!!document.querySelector('.toast')`),false,'old toast did not follow the private tab');
    await openMore();
    await click('[data-testid="more-proxy"]');
    await wait(`document.querySelector('.settings-card form input[type="url"]')`);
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
    await waitForPage(first);
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await wait(`document.querySelector('.tool-private')`);
    assert.equal(await evaluate(`!!document.querySelector('.tool-link,.tool-share,.tool-qr,.site-controls,[data-testid="open-reader"],[data-testid="open-translate"]')`),false);
    const privateBinding = {tabId:firstId, expectedUrl:first.getURL(),documentRevision:activeTab().documentRevision,viewportRevision:snapshot().viewportRevision};
    for (const action of ['readArticle','clearSiteData','setSiteMedia','translatePage']) await assert.rejects(dispatch(action,privateBinding),/无痕/);
    assert.equal(await evaluate(`document.querySelector('[data-testid="zoom-reset"]').textContent`),'100%');
    await click('[data-testid="zoom-out"]');
    await wait(`document.querySelector('[data-testid="zoom-reset"]').textContent==='90%'`);
    await click('[data-testid="open-find"]');
    await typeDraft('[data-testid="find-query"]','private-search-phrase');
    await countIs('未找到');
    await dispatch('switchTab',{id:regular});
    await waitForPage(normal);
    await wait(`!document.querySelector('.page-find,.private-badge')`);
    await clickVisible('[data-testid="open-tab-overview"]');
    await wait(`document.querySelector('.tab-card[data-private="true"]')`);
    assert.doesNotMatch(await evaluate(`document.querySelector('.tab-card[data-private="true"]').outerHTML`),/Local fixture|news\.localhost|private-one/);
    assert.ok(Math.abs(normal.getZoomFactor()-1.1)<0.001);
    await click('[aria-label="返回浏览"]');
    await dispatch('switchTab',{id:firstId});
    await waitForPage(first);
    await wait(`document.querySelector('.private-badge')`);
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
    assert.equal(snapshot().tabs.find(t=>t.id===activeTab().id).zoom,100,'new private group has no zoom history');
    assert.equal(await fresh.executeJavaScript(`document.cookie+':'+(localStorage.test||'')`),':');
    await dispatch('closeTab',{id:activeTab().id});
    assert.equal(await normal.executeJavaScript(`document.cookie+':'+localStorage.test`),'fixture=normal:normal');
    assert.equal(JSON.stringify(snapshot().history),prior);
    // Use only throwaway loopback origins and substitute confirmation dialogs.
    const otherId = await dispatch('newTab');
    await dispatch('navigate',{input:`http://other.localhost:${server.address().port}/other`});
    const other = activeTab().view.webContents;
    await other.executeJavaScript(`localStorage.setItem('test','different origin')`);
    await dispatch('switchTab',{id:regular});
    await waitForPage(normal);
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await wait(`document.querySelector('[data-testid="site-controls"]')`);
    const originalConfirm = dialog.showMessageBox;
    const binding = { tabId:regular, expectedUrl:normal.getURL(), documentRevision:activeTab().documentRevision,viewportRevision:snapshot().viewportRevision };
    try {
      dialog.showMessageBox = async () => ({response:0});
      assert.equal(await dispatch('clearSiteData',binding),false);
      assert.equal(await normal.executeJavaScript('localStorage.test'),'normal');
      dialog.showMessageBox = async (_owner, options) => {
        assert.ok(options.message.includes(origin)); assert.equal(options.defaultId,0); return {response:1};
      };
      await click('[data-testid="clear-site"]');
      await wait(`document.querySelector('[data-testid="site-message"]')`);
      assert.equal(await other.executeJavaScript('localStorage.test'),'different origin');
      assert.equal(await normal.executeJavaScript('document.cookie'),'fixture=normal');
      assert.equal(await normal.executeJavaScript(`localStorage.getItem('test')`),null);
    } finally { dialog.showMessageBox = originalConfirm; }
    await click('[aria-label="返回浏览"]');
    await dispatch('closeTab',{id:otherId});
    // Both the source and text endpoint are synthetic in this isolated partition.
    const requests = [];
    const publicPage = 'https://reader.example.org/news/a%20b';
    partition.protocol.handle('https', async request => {
      const url = new URL(request.url);
      if (url.hostname === 'translate.googleapis.com') {
        requests.push(Object.fromEntries(new URLSearchParams(await request.text())));
        return new Response('[[["本机合成译文","Test only"]]]', {headers:{'content-type':'application/json'}});
      }
      return new Response('<!doctype html><title>Local translation fixture</title><p>Test only</p>',
        {headers:{'content-type':'text/html; charset=utf-8'}});
    });
    try {
      const publicId = await dispatch('newTab');
      await dispatch('navigate',{input:publicPage+'?discard=not-shared#discard'});
      await waitForPage(activeTab().view.webContents);
      await wait(`document.querySelector('.address-bar input')?.value.includes('not-shared')`);
      await openMore();
      await click('[data-testid="open-page-tools"]');
      await click('[data-testid="change-media"]');
      await wait(`document.querySelector('[data-testid="change-media"]')?.textContent==='恢复询问'`);
      await click('[data-testid="change-media"]');
      await wait(`document.querySelector('[data-testid="change-media"]')?.textContent==='本次会话阻止'`);
      await click('[data-testid="open-translate"]');
      await wait(`document.querySelector('[data-testid="translation-panel"]')`);
      assert.equal(requests.length,0);
      assert.equal(activeTab().id,publicId);
      await click('[data-testid="translation-consent"]');
      await click('[data-testid="confirm-translate"]');
      await wait(`document.querySelector('[data-testid="translation-status"]')?.textContent.includes('翻译完成')`);
      assert.equal(requests.length,1);
      assert.deepEqual(requests[0],{sl:'auto',tl:'zh-CN',q:'Test only'});
      assert.equal(activeTab().id,publicId);
      assert.equal(await activeTab().view.webContents.executeJavaScript(`document.querySelector('[data-mica-translation]')?.textContent`),'本机合成译文');
      await click('[data-testid="restore-translate"]');
      await wait(`document.querySelector('[data-testid="translation-status"]')?.textContent.includes('尚未翻译')`);
      await click('[data-testid="translation-return"]');
      await dispatch('closeTab',{id:publicId});
      assert.equal(activeTab().id,regular);
    } finally { partition.protocol.unhandle('https'); }
    console.log('MICA_TRANSLATE_OK service=intercepted consent=explicit before-confirm=zero tab=same body=text-only restore=true media=block-reset');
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
    await wait(`document.querySelector('[data-testid="action-error-code"]')?.textContent==='CAPACITY_EXCEEDED'`);
    assert.equal(snapshot().tabs.length,40,'refused new tab preserves the capacity boundary');
    assert.equal(await evaluate(`document.querySelector('[aria-label="自定义拦截"]')?.value`),'draft.example');
    await click('[aria-label="返回浏览"]');
    for (const id of extra.reverse()) await dispatch('closeTab',{id});
    assert.equal(snapshot().tabs.length,1);
    console.log('MICA_PRIVATE_PANEL_OK close=confirmed failed-new-tab=draft-preserved');
    for (const file of ['session.json','history.json','browser.json','downloads.json','adblock.json','site-zoom.json']) {
      if (fs.existsSync(dataPath(file))) assert.doesNotMatch(fs.readFileSync(dataPath(file),'utf8'),/private-(one|two|paused|fresh|file|draft|popup|search-phrase)/);
    }
    console.log('MICA_COMFORT_OK homepage=edited wallpaper=fixture sidebar=resized article=text-only icons=png site=isolated cancel=preserved cookie=preserved');
    console.log('MICA_TAB_TOOLS_OK cards=sorted drag=synthetic pin=persisted reopen=fresh find=native zoom=isolated qr=rendered widths=395,627,820,1430');
    console.log('MICA_PRIVACY_OK isolated=memory storage=rotated normal=preserved history=clean session=clean');
  } finally {
    nativeMenu.restore();
    if (slowRes) slowRes.destroy();
    server.close(); server.closeAllConnections();
  }
}
module.exports = { run };
