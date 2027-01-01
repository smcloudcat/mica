// Opt-in offline acceptance test for Mica 0.7.1 features. main.cjs allocates a
// disposable userData and downloads path first; only loopback HTTP fixtures
// and a substituted save dialog are used. No external network is contacted.
const assert = require('node:assert/strict');
const crypto = require('node:crypto');
const fs = require('node:fs');
const http = require('node:http');
const path = require('node:path');
const { once } = require('node:events');

async function run({ dispatch, activeTab, snapshot, window, dataPath, dialog, state }) {
  const chrome = window.webContents;
  const nativeMenu = require('./test-native-menu.cjs').observe(require('electron').Menu);
  const evaluate = async expression => {
    let timer;
    try {
      return await Promise.race([chrome.executeJavaScript(expression), new Promise((_, reject) => {
        timer = setTimeout(() => reject(new Error(`No renderer response: ${expression.slice(0, 180)}`)), 15000);
      })]);
    } finally { clearTimeout(timer); }
  };
  const wait = async expression => {
    const ok = await evaluate(`new Promise(resolve => {
      const end = Date.now() + 12000;
      function check(){ if (${expression}) return resolve(true);
        if(Date.now() > end) return resolve(false); setTimeout(check, 30); } check();
    })`);
    assert.ok(ok, `Media UI timed out: ${expression}`);
  };
  const waitState = async (probe, label, timeout = 15000) => {
    const end = Date.now() + timeout;
    while (Date.now() < end) {
      let value;
      try { value = probe(); } catch { value = null; }
      if (value) return value;
      await new Promise(resolve => setTimeout(resolve, 40));
    }
    assert.fail(`Media state timed out: ${label}`);
  };
  const click = async selector => {
    if (nativeMenu.choose(selector)) return;
    await wait(`document.querySelector(${JSON.stringify(selector)})`);
    await evaluate(`document.querySelector(${JSON.stringify(selector)}).click()`);
  };
  const clickText = async (selector, text) => {
    const ok = await evaluate(`(() => {
      const el = [...document.querySelectorAll(${JSON.stringify(selector)})].find(e => (e.textContent || '').trim().includes(${JSON.stringify(text)}));
      if (!el) return false; el.click(); return true;
    })()`);
    assert.ok(ok, `Missing clickable ${selector} containing ${text}`);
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
  const setSelect = async (selector, value) => {
    const ok = await evaluate(`(() => {
      const el = document.querySelector(${JSON.stringify(selector)});
      if (!el) return false;
      const setter = Object.getOwnPropertyDescriptor(HTMLSelectElement.prototype, 'value').set;
      setter.call(el, ${JSON.stringify(String(value))});
      el.dispatchEvent(new Event('change', {bubbles:true}));
      return true;
    })()`);
    assert.ok(ok, `Missing select ${selector}`);
  };
  const showOverview = async () => {
    if (!(await evaluate(`!!document.querySelector('[data-testid="tab-overview"]')`)))
      await click('[data-testid="open-tab-overview"]');
    await wait(`document.querySelector('[data-testid="tab-overview"]')`);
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
  const organize = async () => {
    if (!(await evaluate(`!!document.querySelector('[data-testid="tab-organize-bar"]')`)))
      await click('[data-testid="tab-organize-toggle"]');
    await wait(`document.querySelector('[data-testid="tab-organize-bar"]')`);
  };
  const layout = async (condition, width) => {
    await wait(`(${condition}) && Math.abs(innerWidth-${width})<=1`);
    const overflow = await evaluate(`new Promise(resolve => requestAnimationFrame(()=>requestAnimationFrame(()=>{
      const boxes = document.querySelectorAll('.app,.toolbar,.address-bar,.panel-page,.panel-header,.custom-search,.custom-search input,.download-controls,.download-batch,.download-item,.download-limit,.download-list,.watch,.watch-details,.watch-row,.tw-grid,.tab-card,.tw-sleep,.page-tools,.tool-card');
      resolve([...boxes].filter(el=>el.scrollWidth>el.clientWidth+1 || el.getBoundingClientRect().right>innerWidth+1).map(el=>el.className));
    })))`);
    assert.deepEqual(overflow, [], `panel overflows ${width}px: ${overflow.join(',')}`);
  };
  const binding = () => ({
    tabId: activeTab().id,
    expectedUrl: activeTab().url,
    viewportRevision: snapshot().viewportRevision,
    documentRevision: activeTab().documentRevision ?? 0,
  });
  const browserState = () => {
    try { return JSON.parse(fs.readFileSync(dataPath('browser.json'), 'utf8')); } catch { return {}; }
  };
  if (chrome.isLoadingMainFrame()) await once(chrome, 'did-finish-load');
  await wait('document.querySelector(".app")');
  window.setMinimumSize(340, 500);
  window.setContentSize(940, 900);
  await wait('Math.abs(innerWidth-940)<=1');

  const blobA = crypto.randomBytes(384 * 1024);
  const blobB = crypto.randomBytes(192 * 1024);
  const requests = [];
  const longPage = `<!doctype html><html><head><meta charset="utf-8"><title>Mica long fixture</title>
<style>body{margin:0;font:16px sans-serif}section{height:360px;padding:20px;box-sizing:border-box;border-bottom:1px solid #ddd}</style></head>
<body><h1>离线长页面</h1>${Array.from({ length: 8 }, (_, i) => `<section><h2>第 ${i + 1} 段</h2><p>Mica offline page save fixture paragraph ${i + 1}. 保存当前已加载内容。</p></section>`).join('')}</body></html>`;
  const serveBlob = (req, res, body) => {
    const total = body.length;
    res.setHeader('Accept-Ranges', 'bytes');
    res.setHeader('ETag', `"${crypto.createHash('sha1').update(body).digest('hex').slice(0, 16)}"`);
    res.setHeader('Content-Type', 'application/octet-stream');
    const range = req.headers.range;
    if (range) {
      const match = /^bytes=(\d+)-(\d*)$/.exec(range);
      if (!match) { res.statusCode = 416; return res.end(); }
      const start = Number(match[1]);
      const end = match[2] === '' ? total - 1 : Number(match[2]);
      if (start > end || end >= total) {
        res.statusCode = 416;
        res.setHeader('Content-Range', `bytes */${total}`);
        return res.end();
      }
      res.statusCode = 206;
      res.setHeader('Content-Range', `bytes ${start}-${end}/${total}`);
      res.setHeader('Content-Length', end - start + 1);
      return res.end(body.subarray(start, end + 1));
    }
    res.statusCode = 200;
    res.setHeader('Content-Length', total);
    res.end(body);
  };
  const server = http.createServer((req, res) => {
    res.setHeader('Cache-Control', 'no-store');
    const url = new URL(req.url, 'http://127.0.0.1');
    requests.push(url.pathname + url.search);
    if (url.pathname === '/file-a.bin') return serveBlob(req, res, blobA);
    if (url.pathname === '/file-b.bin') return serveBlob(req, res, blobB);
    if (url.pathname === '/page' || url.pathname === '/search') {
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      return res.end(longPage);
    }
    if (url.pathname === '/form') {
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      return res.end('<!doctype html><meta charset="utf-8"><title>Mica form fixture</title><body><h1>表单页</h1><input aria-label="field"></body>');
    }
    if (url.pathname === '/video') {
      res.setHeader('Content-Type', 'text/html; charset=utf-8');
      return res.end('<!doctype html><meta charset="utf-8"><title>Mica video fixture</title><body><h1>视频页</h1><video width="640" height="360"></video></body>');
    }
    res.statusCode = 404;
    res.end('not found');
  });
  server.listen(0, '127.0.0.1');
  await once(server, 'listening');
  const origin = `http://127.0.0.1:${server.address().port}`;
  const goto = async route => {
    await dispatch('navigate', { input: origin + route });
    await waitState(() => activeTab().url === origin + route && !activeTab().loading && activeTab().view, `load ${route}`);
    await wait(`document.querySelector('.address-bar input')?.value === ${JSON.stringify(origin + route)} && !document.querySelector('.nav-buttons .spin')`);
  };
  try {
    // A. Custom search template: preview validation, persistence and navigation.
    await clickText('.sidebar-bottom button', '设置');
    await wait(`document.querySelector('[data-testid="settings-home"]')`);
    await click('[data-testid="settings-group-browsing"]');
    await wait(`document.querySelector('[data-testid="search-engine"]')`);
    await setSelect('[data-testid="search-engine"]', 'custom');
    await wait(`document.querySelector('[data-testid="custom-search"]')`);
    await typeDraft('[data-testid="search-template"]', 'javascript:%s');
    await click('[data-testid="save-search-template"]');
    await wait(`document.querySelector('[data-testid="search-template-error"]')?.textContent.includes('HTTP')`);
    assert.equal(state.settings.searchEngine, 'bing');
    assert.equal(browserState().settings?.searchEngine ?? 'bing', 'bing');
    const template = `${origin}/search?q=%s`;
    await typeDraft('[data-testid="search-template"]', template);
    await click('[data-testid="save-search-template"]');
    await wait(`!document.querySelector('[data-testid="search-template-error"]')`);
    await waitState(() => state.settings.searchEngine === 'custom' && state.settings.searchTemplate === template && browserState().settings?.searchEngine === 'custom' && browserState().settings?.searchTemplate === template, 'search template saved');
    for (const width of [395, 627, 820, 1430]) {
      window.setContentSize(width, 900);
      await layout(`document.querySelector('[data-testid="custom-search"]')`, width);
    }
    window.setContentSize(940, 900);
    await wait('Math.abs(innerWidth-940)<=1');
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    await evaluate(`document.querySelector('.address-bar input').focus()`);
    await typeDraft('.address-bar input', 'orbit 实验');
    await evaluate(`document.querySelector('.address-bar').requestSubmit()`);
    const searched = `${origin}/search?q=orbit%20%E5%AE%9E%E9%AA%8C`;
    await waitState(() => activeTab().url === searched && !activeTab().loading && activeTab().view, 'custom search navigated');
    assert.ok(requests.includes('/search?q=orbit%20%E5%AE%9E%E9%AA%8C'), 'custom search hit the loopback template');
    await wait(`document.querySelector('.address-bar input')?.value === ${JSON.stringify(searched)}`);
    await clickText('.sidebar-bottom button', '设置');
    await wait(`document.querySelector('[data-testid="settings-home"]')`);
    await click('[data-testid="settings-group-browsing"]');
    await wait(`document.querySelector('[data-testid="clear-search-template"]')`);
    await click('[data-testid="clear-search-template"]');
    await waitState(() => state.settings.searchEngine === 'bing' && state.settings.searchTemplate === '' && (browserState().settings?.searchEngine ?? 'bing') === 'bing', 'search template cleared');
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    console.log('MICA_MEDIA_SEARCH_OK custom=validated template=persisted navigation=encoded cleared=true');

    // B. Page save: long PNG screenshot, PDF and cancel through the real UI.
    await goto('/page');
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await wait(`document.querySelector('[data-testid="save-png"]')`);
    const pageBox = await activeTab().view.webContents.executeJavaScript(`({
      width: document.documentElement.clientWidth,
      height: Math.max(document.documentElement.scrollHeight, document.body.scrollHeight),
      dpr: devicePixelRatio,
    })`);
    const pngPath = dataPath('long-shot.png');
    const pdfPath = dataPath('page.pdf');
    const nativeSave = dialog.showSaveDialog;
    try {
      dialog.showSaveDialog = async (_owner, options) => {
        assert.match(options.title, /长截图|PDF/);
        return { canceled: false, filePath: options.title.includes('PDF') ? pdfPath : pngPath };
      };
      await click('[data-testid="save-png"]');
      await waitState(() => fs.existsSync(pngPath) && fs.statSync(pngPath).size > 1000, 'png written', 25000);
      await wait(`document.querySelector('[data-testid="save-message"]')?.textContent==='已保存到所选位置。' && !document.querySelector('[data-testid="save-png"]').disabled`);
      const png = fs.readFileSync(pngPath);
      assert.equal(png.subarray(0, 8).toString('hex'), '89504e470d0a1a0a');
      const pngWidth = png.readUInt32BE(16), pngHeight = png.readUInt32BE(20);
      assert.ok(pngWidth >= 600 && pngHeight >= 2000, `long screenshot ${pngWidth}x${pngHeight}`);
      // Capture pixels follow the runner DPI and window width, so compare the
      // full-page aspect ratio with the page's own layout instead of fixed sizes.
      const expectedRatio = pageBox.height / pageBox.width;
      const actualRatio = pngHeight / pngWidth;
      assert.ok(Math.abs(actualRatio - expectedRatio) / expectedRatio < 0.08,
        `long screenshot ${pngWidth}x${pngHeight} ratio ${actualRatio.toFixed(3)} vs page ${pageBox.width}x${pageBox.height}@${pageBox.dpr} ratio ${expectedRatio.toFixed(3)}`);
      assert.ok(await evaluate(`!!document.querySelector('[data-testid="save-png"]') && document.querySelector('.panel-page')?.scrollWidth <= innerWidth + 1`), 'page tools panel restored after capture');
      await click('[data-testid="save-pdf"]');
      await waitState(() => fs.existsSync(pdfPath) && fs.statSync(pdfPath).size > 500, 'pdf written', 30000);
      await wait(`document.querySelector('[data-testid="save-message"]')?.textContent==='已保存到所选位置。' && !document.querySelector('[data-testid="save-pdf"]').disabled`);
      assert.equal(fs.readFileSync(pdfPath).subarray(0, 5).toString('ascii'), '%PDF-');
      dialog.showSaveDialog = async () => ({ canceled: true });
      await click('[data-testid="save-png"]');
      await wait(`document.querySelector('[data-testid="save-message"]')?.textContent==='已取消保存。'`);
      assert.ok(!fs.readdirSync(path.dirname(pngPath)).some(name => name.startsWith('.mica-')), 'no temporary save files remain');
    } finally { dialog.showSaveDialog = nativeSave; }
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    console.log('MICA_MEDIA_SAVE_OK png=long pdf=magic cancel=clean');

    // C. Video IPC: the isolated-world script runs and reports honest refusals.
    await goto('/video');
    const videoBinding = binding();
    assert.equal(await dispatch('videoControl', { ...videoBinding, command: 'sample' }), null, 'no eligible video yields null');
    await assert.rejects(dispatch('videoControl', { ...videoBinding, command: 'pip' }), /未找到可用视频/);
    await assert.rejects(dispatch('videoControl', { ...videoBinding, command: 'seek', seconds: 5, duration: 0 }), /无效的视频操作/);
    await assert.rejects(dispatch('videoControl', { ...videoBinding, command: 'skip', seconds: 10 }), /无效的视频操作/);
    await openMore();
    await click('[data-testid="open-page-tools"]');
    await wait(`document.querySelector('[data-testid="save-png"]')`);
    await clickText('.tool-action', '视频画中画');
    await wait(`document.querySelector('[data-testid="action-error-code"]')?.textContent==='INVALID_INPUT'`);
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    console.log('MICA_MEDIA_VIDEO_OK sample=null pip=refused seek=validated');

    // D. Watch progress panel: seeded ordinary history row renders, then forget clears it.
    const watchUrl = origin + '/video';
    assert.ok(snapshot().history.some(row => row.url === watchUrl), 'visited video page is in history');
    const seed = JSON.stringify([{ url: watchUrl, position: 42, duration: 120, time: Date.now() }]);
    await evaluate(`localStorage.setItem('mica.watch.v1', ${JSON.stringify(seed)})`);
    const reloaded = once(chrome, 'did-finish-load');
    chrome.reload();
    await reloaded;
    await wait(`document.querySelector('.app') && document.querySelector('.address-bar input')?.value === ${JSON.stringify(watchUrl)}`);
    await clickText('.side-item', '浏览足迹');
    await wait(`document.querySelector('[data-testid="history-tab-watch"]')`);
    await click('[data-testid="history-tab-watch"]');
    await wait(`document.querySelector('[data-testid="watch-panel"]')`);
    assert.match(await evaluate(`document.querySelector('[data-testid="watch-open"]').textContent`), /1 条/);
    await click('[data-testid="watch-open"]');
    await wait(`document.querySelector('[data-testid="watch-resume"]')`);
    assert.match(await evaluate(`document.querySelector('.watch-row small')?.textContent || ''`), /00:42 \/ 02:00/);
    for (const width of [395, 627, 820, 1430]) {
      window.setContentSize(width, 900);
      await layout(`document.querySelector('.watch-row')`, width);
    }
    window.setContentSize(940, 900);
    await wait('Math.abs(innerWidth-940)<=1');
    await click('[data-testid="watch-forget"]');
    await wait(`document.querySelector('[data-testid="watch-open"]')?.textContent.includes('0 条') && localStorage.getItem('mica.watch.v1') === null`);
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    console.log('MICA_MEDIA_WATCH_OK panel=row forget=cleared');

    // E. Batch downloads: shared limit, pause/resume, samples, cleanup keeps files.
    await clickText('.sidebar-bottom button', '设置');
    await wait(`document.querySelector('[data-testid="settings-home"]')`);
    await click('[data-testid="settings-group-network"]');
    await wait(`document.querySelector('select[aria-label="整体下载限速"]')`);
    await setSelect('select[aria-label="整体下载限速"]', 128);
    await waitState(() => state.settings.downloadLimit === 128 && browserState().settings?.downloadLimit === 128, 'rate limit saved');
    await click('[aria-label="返回浏览"]');
    await clickText('.sidebar-bottom button', '下载');
    await wait(`document.querySelector('input[aria-label="下载链接"]')`);
    const addDownload = async name => {
      await typeDraft('input[aria-label="下载链接"]', `${origin}/${name}`);
      await clickText('.input-card button', '新建下载');
    };
    // Count bridge events from the real renderer while downloads run.
    await evaluate(`(()=>{window.__micaDlEvents={downloads:0,snapshots:0};if(!window.__micaDlProbe){window.__micaDlProbe=true;window.mica.onEvent(e=>{if(e.type==='downloads')window.__micaDlEvents.downloads++;else if(e.type==='snapshot')window.__micaDlEvents.snapshots++;})}return true})()`);
    await addDownload('file-a.bin');
    await waitState(() => snapshot().downloads.length === 1, 'first download queued');
    await wait(`document.querySelector('input[aria-label="下载链接"]')?.value === ''`);
    await addDownload('file-b.bin');
    await waitState(() => snapshot().downloads.length === 2, 'second download queued');
    await wait(`document.querySelectorAll('.download-item').length === 2 && document.querySelector('[data-testid="download-controls"]')`);
    await waitState(() => snapshot().downloads.every(row => row.status === 'downloading' && row.received > 0), 'downloads streaming', 10000);
    // 0.8.1: streaming progress must arrive as lightweight downloads deltas, not whole snapshots.
    await evaluate(`window.__micaDlEvents={downloads:0,snapshots:0};true`);
    await wait(`window.__micaDlEvents.downloads >= 2`);
    await new Promise(resolve => setTimeout(resolve, 650));
    const liveEvents = await evaluate(`window.__micaDlEvents`);
    assert.ok(liveEvents.downloads >= 2, 'download progress arrives as downloads events');
    assert.equal(liveEvents.snapshots, 0, 'download progress must not send full snapshots');
    assert.ok(snapshot().downloads.every(row => row.received > 0), 'downloads still streaming during event probe');
    await click('input[aria-label="全选当前下载结果"]');
    await wait(`!document.querySelector('[data-testid="batch-pause"]').disabled`);
    await click('[data-testid="batch-pause"]');
    await waitState(() => snapshot().downloads.every(row => row.status === 'paused' || row.status === 'completed'), 'downloads paused');
    assert.ok(snapshot().downloads.some(row => row.status === 'paused' && row.received > 0 && row.received < row.total), 'paused mid-transfer');
    for (const width of [395, 627, 820, 1430]) {
      window.setContentSize(width, 900);
      await layout(`document.querySelector('[data-testid="download-controls"]')`, width);
    }
    window.setContentSize(940, 900);
    await wait('Math.abs(innerWidth-940)<=1');
    await wait(`!document.querySelector('input[aria-label="全选当前下载结果"]').disabled && !document.querySelector('input[aria-label="全选当前下载结果"]').checked`);
    await click('input[aria-label="全选当前下载结果"]');
    await click('[data-testid="batch-resume"]');
    await waitState(() => { const rows = snapshot().downloads; return rows.length === 2 && rows.every(row => row.status === 'completed'); }, 'downloads completed', 25000);
    const completed = snapshot().downloads;
    const byName = Object.fromEntries(completed.map(row => [row.name, row]));
    assert.ok(byName['file-a.bin'] && byName['file-b.bin'], 'both downloads listed');
    assert.ok(byName['file-a.bin'].path.startsWith(dataPath('downloads')), 'download stayed in disposable profile');
    assert.ok(fs.readFileSync(byName['file-a.bin'].path).equals(blobA), 'file A matches');
    assert.ok(fs.readFileSync(byName['file-b.bin'].path).equals(blobB), 'file B matches');
    for (const row of completed) {
      assert.ok(Array.isArray(row.samples) && row.samples.length <= 40 && row.samples.every(value => Number.isFinite(value) && value >= 0), 'bounded speed samples');
    }
    const persisted = fs.readFileSync(dataPath('downloads.json'), 'utf8');
    assert.doesNotMatch(persisted, /"samples"|"headers"/);
    await wait(`document.querySelectorAll('.download-chart').length >= 1`);
    await wait(`!document.querySelector('input[aria-label="全选当前下载结果"]').disabled && !document.querySelector('input[aria-label="全选当前下载结果"]').checked`);
    await click('input[aria-label="全选当前下载结果"]');
    await click('[data-testid="batch-remove-completed"]');
    await waitState(() => snapshot().downloads.length === 0, 'completed records removed');
    await wait(`document.querySelector('.download-item') === null`);
    assert.ok(fs.existsSync(byName['file-a.bin'].path) && fs.existsSync(byName['file-b.bin'].path), 'files kept after clearing records');
    await dispatch('settings', { downloadLimit: 0 });
    assert.equal(state.settings.downloadLimit, 0);
    await click('[aria-label="返回浏览"]');
    await wait(`!document.querySelector('.panel-page')`);
    console.log('MICA_MEDIA_DOWNLOAD_OK batch=pause+resume limit=128 samples=bounded cleanup=kept');

    // F. Tab sleep: background view released, reloaded on return; forms refused.
    const videoId = activeTab().id;
    const sleepHome = await dispatch('newTab');
    assert.equal(activeTab().id, sleepHome);
    await wait(`document.querySelector('.address-bar input')?.value === ''`);
    await showOverview();
    await organize();
    await wait(`document.querySelector('.tab-card[data-tab-id="${videoId}"] [data-testid="tab-sleep"]')`);
    for (const width of [395, 627, 820, 1430]) {
      window.setContentSize(width, 900);
      await layout(`document.querySelector('.tab-card[data-tab-id="${videoId}"] [data-testid="tab-sleep"]')`, width);
    }
    window.setContentSize(940, 900);
    await wait('Math.abs(innerWidth-940)<=1');
    await evaluate('(() => { window.confirm = () => true; return true; })()');
    await click(`.tab-card[data-tab-id="${videoId}"] [data-testid="tab-sleep"]`);
    await waitState(() => snapshot().tabs.find(tab => tab.id === videoId)?.sleeping === true, 'tab slept');
    assert.equal(state.tabs.find(tab => tab.id === videoId).view, null, 'sleeping tab released its view');
    await click(`.tab-card[data-tab-id="${videoId}"] [data-testid="tab-switch"]`);
    await waitState(() => activeTab().id === videoId && activeTab().url === watchUrl && !activeTab().loading && activeTab().view && snapshot().tabs.find(tab => tab.id === videoId)?.sleeping === false, 'sleeping tab reloaded');
    assert.equal(await activeTab().view.webContents.executeJavaScript('document.title'), 'Mica video fixture');
    await showOverview();
    const formTab = await dispatch('newTab');
    await dispatch('navigate', { input: origin + '/form' });
    await waitState(() => activeTab().id === formTab && activeTab().url === origin + '/form' && !activeTab().loading && activeTab().view, 'form page loaded');
    const formHome = await dispatch('newTab');
    assert.equal(activeTab().id, formHome);
    await wait(`document.querySelector('.address-bar input')?.value === ''`);
    await showOverview();
    await organize();
    await wait(`document.querySelector('.tab-card[data-tab-id="${formTab}"] [data-testid="tab-sleep"]')`);
    const formRow = snapshot().tabs.find(tab => tab.id === formTab);
    await assert.rejects(dispatch('sleepTab', {
      id: formTab, tabId: formHome, viewportRevision: snapshot().viewportRevision,
      documentRevision: formRow.documentRevision, expectedUrl: origin + '/form',
    }), /含表单|无法安全休眠/);
    assert.ok(state.tabs.find(tab => tab.id === formTab).view, 'refused sleep kept the view');
    await evaluate('(() => { window.confirm = () => true; return true; })()');
    await click(`.tab-card[data-tab-id="${formTab}"] [data-testid="tab-sleep"]`);
    await wait(`document.querySelector('[data-testid="action-error-code"]')?.textContent==='OPERATION_FAILED'`);
    assert.equal(snapshot().tabs.find(tab => tab.id === formTab)?.sleeping, false);
    await dispatch('closeTab', { id: formHome });
    await dispatch('closeTab', { id: formTab });
    console.log('MICA_MEDIA_SLEEP_OK background=released refused=form reloaded=true');

    // G. Private tabs refuse video, page save and sleep controls.
    const normalBeforePrivate = activeTab().id;
    const privateId = await dispatch('newTab', { isPrivate: true });
    await dispatch('navigate', { input: watchUrl });
    await waitState(() => activeTab().id === privateId && activeTab().url === watchUrl && !activeTab().loading && activeTab().view, 'private page loaded');
    const privateBinding = binding();
    await assert.rejects(dispatch('videoControl', { ...privateBinding, command: 'sample' }), /无痕/);
    await assert.rejects(dispatch('savePage', { ...privateBinding, format: 'png' }), /无痕/);
    await assert.rejects(dispatch('sleepTab', {
      id: privateId, tabId: privateId, viewportRevision: privateBinding.viewportRevision,
      documentRevision: privateBinding.documentRevision, expectedUrl: watchUrl,
    }), /无痕/);
    await dispatch('closeTab', { id: privateId });
    assert.equal(activeTab().id, normalBeforePrivate, 'closing the private tab returns to the previous normal tab');
    assert.equal(snapshot().tabs.some(tab => tab.isPrivate), false, 'no private tab remains');
    console.log('MICA_MEDIA_OK search=custom+validated downloads=batch+limit+samples+cleanup page=png+pdf+cancel video=ipc+refused watch=panel+forget sleep=allowed+refused private=refused widths=395,627,820,1430');
  } finally {
    nativeMenu.restore();
    server.close();
    server.closeAllConnections();
  }
}

module.exports = { run };
