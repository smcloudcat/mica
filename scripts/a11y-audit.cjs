/* 无障碍预览审计（B6）：在真实渲染页面上检查可访问名称与触控命中区。
   用法：先 npm run build 与 npm run preview，再 node scripts/a11y-audit.cjs http://127.0.0.1:4173 windows 1280 900
   需要本机 Chrome；输出各屏未命名控件与过小命中区（应为空）。 */
const { spawn } = require('child_process');
const path = require('path');

const CHROME = 'C:/Program Files/Google/Chrome/Application/chrome.exe';

const AUDIT = `(() => {
  const vis = el => {
    const r = el.getBoundingClientRect();
    const s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none'
      && r.bottom > 0 && r.top < innerHeight && r.right > 0 && r.left < innerWidth;
  };
  const name = el => {
    const aria = (el.getAttribute('aria-label') || '').trim();
    if (aria) return aria;
    const labelled = el.getAttribute('aria-labelledby');
    if (labelled) {
      const t = labelled.split(/\\s+/).map(id => document.getElementById(id)?.textContent || '').join(' ').trim();
      if (t) return t;
    }
    const title = (el.getAttribute('title') || '').trim();
    if (title) return title;
    const text = (el.innerText || el.textContent || '').replace(/\\s+/g, ' ').trim();
    if (text) return text;
    const ph = (el.getAttribute('placeholder') || '').trim();
    if (ph) return ph;
    if (el.labels && el.labels[0]) return (el.labels[0].innerText || '').trim();
    return '';
  };
  const sel = 'button, a[href], input:not([type=hidden]), select, textarea, [role=button], [role=tab], [role=switch], [role=checkbox]';
  const controls = [...document.querySelectorAll(sel)].filter(vis).filter(el => el.getAttribute('aria-hidden') !== 'true');
  const unnamed = [];
  const tiny = [];
  for (const el of controls) {
    const n = name(el);
    if (!n) unnamed.push((el.tagName + '.' + (el.className || '')).slice(0, 80) + ' | ' + el.outerHTML.slice(0, 100));
    const r = el.getBoundingClientRect();
    if ((el.tagName === 'BUTTON' || el.getAttribute('role') === 'button' || el.getAttribute('role') === 'tab') && (r.height < 32 || r.width < 24)) {
      tiny.push(n.slice(0, 24) + ' ' + Math.round(r.width) + 'x' + Math.round(r.height));
    }
  }
  const headings = [...document.querySelectorAll('h1,h2,h3')].filter(vis).map(h => h.tagName + ':' + (h.innerText || '').trim().slice(0, 20));
  const dialog = document.querySelector('[role="dialog"],[aria-modal="true"]');
  return { url: location.pathname + location.search, controls: controls.length, unnamed, tiny, headings: headings.slice(0, 4), dialog: !!dialog };
})()`;

async function main() {
  const [base, platform, w, h] = process.argv.slice(2);
  const PORT = 9400 + Math.floor(Math.random() * 400);
  const profile = path.join(process.env.TEMP || '/tmp', 'a11y-chrome-' + process.pid);
  const chrome = spawn(CHROME, [
    '--headless=new', '--disable-gpu', '--hide-scrollbars',
    `--remote-debugging-port=${PORT}`, `--user-data-dir=${profile}`,
    '--no-first-run', '--no-default-browser-check', '--disable-extensions', 'about:blank',
  ], { stdio: 'ignore' });
  let targets = null;
  for (let i = 0; i < 60; i++) {
    try {
      const r = await fetch(`http://127.0.0.1:${PORT}/json/list`);
      targets = await r.json();
      if (targets.some(t => t.type === 'page')) break;
    } catch {}
    await new Promise(r => setTimeout(r, 200));
  }
  if (!targets) throw new Error('devtools not reachable');
  const page = targets.find(t => t.type === 'page');
  const ws = new WebSocket(page.webSocketDebuggerUrl);
  let id = 0;
  const pending = new Map();
  const events = [];
  ws.addEventListener('message', ev => {
    const msg = JSON.parse(ev.data);
    if (msg.id && pending.has(msg.id)) {
      const { resolve, reject } = pending.get(msg.id);
      pending.delete(msg.id);
      msg.error ? reject(new Error(JSON.stringify(msg.error))) : resolve(msg.result);
    } else if (msg.method) events.push(msg.method);
  });
  await new Promise((res, rej) => { ws.addEventListener('open', res); ws.addEventListener('error', rej); });
  const send = (method, params = {}) => new Promise((resolve, reject) => {
    const mid = ++id;
    pending.set(mid, { resolve, reject });
    ws.send(JSON.stringify({ id: mid, method, params }));
  });
  const evaluate = async expression => {
    const r = await send('Runtime.evaluate', { expression, returnByValue: true, awaitPromise: true });
    if (r.exceptionDetails) throw new Error('eval failed: ' + JSON.stringify(r.exceptionDetails).slice(0, 400));
    return r.result.value;
  };
  await send('Page.enable');
  await send('Runtime.enable');
  await send('Emulation.setDeviceMetricsOverride', { width: +w, height: +h, deviceScaleFactor: 1, mobile: platform === 'android' });
  const url = base + (platform === 'android' ? '/?platform=android' : '/');
  await send('Page.navigate', { url });
  for (let i = 0; i < 80 && !events.includes('Page.loadEventFired'); i++) await new Promise(r => setTimeout(r, 100));
  await new Promise(r => setTimeout(r, 1200));
  const sleep = ms => new Promise(r => setTimeout(r, ms));
  const click = async (sel, wait = 700) => {
    const ok = await evaluate(`(() => { const el = document.querySelector(${JSON.stringify(sel)}); if (!el) return false; el.click(); return true; })()`);
    if (!ok) throw new Error('missing ' + sel);
    await sleep(wait);
  };
  const results = [];
  const audit = async label => {
    const res = await evaluate(AUDIT);
    results.push({ label, ...res });
  };
  await audit('start');
  const openSettings = async () => {
    if (platform === 'android') {
      await click('[data-testid="mobile-menu"]');
      await click('[data-testid="drawer-settings"]', 800);
    } else {
      await click('.sidebar-bottom button[title="设置"]', 800);
    }
  };
  const steps = plan(platform, { click, evaluate, sleep });
  for (const [label, fn] of steps) {
    try { await fn(); await sleep(500); await audit(label); }
    catch (err) { results.push({ label, error: String(err.message || err).slice(0, 120) }); }
  }
  console.log(JSON.stringify(results, null, 1));
  try { await send('Browser.close'); } catch {}
  chrome.kill();
  process.exit(0);
}

function plan(platform, h) {
  const { click, evaluate, sleep } = h;
  const back = async () => {
    if (platform === 'android') await click('[data-testid="panel-back"]', 500);
    else await click('[data-testid="panel-back-link"]', 500);
  };
  const openGroup = async id => {
    await click(`[data-testid="settings-group-${id}"]`, 700);
  };
  const fromSidebar = async label => {
    if (platform === 'android') {
      await click('[data-testid="panel-back"]', 400);
    } else if (await evaluate(`!!document.querySelector('[data-testid="panel-back-link"]')`)) {
      await click('[data-testid="panel-back-link"]', 400);
    }
    return label;
  };
  return [
    ['drawer', async () => {
      if (platform === 'android') await click('[data-testid="mobile-menu"]', 700);
    }],
    ['settings', async () => {
      if (platform === 'android') {
        await click('[data-testid="drawer-settings"]', 900);
      } else {
        await click('.sidebar-bottom button[title="设置"]', 900);
      }
    }],
    ['settings-appearance', async () => { await openGroup('appearance'); }],
    ['settings-browsing', async () => { await fromSidebar(); await openGroup('browsing'); }],
    ['settings-privacy', async () => { await fromSidebar(); await openGroup('privacy'); }],
    ['settings-network', async () => { await fromSidebar(); await openGroup('network'); }],
    ['settings-migration', async () => { await fromSidebar(); await openGroup('migration'); }],
    ['settings-advanced', async () => { await fromSidebar(); await openGroup('advanced'); }],
    ['settings-about', async () => { await click('[data-testid="settings-open-about"]', 700); }],
    ['settings-home-again', async () => { await fromSidebar(); }],
  ];
}

main().catch(err => { console.error('AUDIT_FAILED', err); process.exit(1); });
