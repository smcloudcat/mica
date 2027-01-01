// Isolated Electron profile, real ICE gathering, loopback destinations only.
const assert = require('node:assert/strict');
const dgram = require('node:dgram');
const { once } = require('node:events');
const fs = require('node:fs');
const http = require('node:http');
const os = require('node:os');
const path = require('node:path');
const { _electron } = require('playwright');
const { localProxyConfig } = require('../desktop/network-privacy.cjs');

const root = path.resolve(__dirname, '..');
const option = name => process.argv.slice(2).find(arg => arg.startsWith(`--${name}=`))?.slice(name.length + 3);
const host = '127.0.0.1';

async function gather(port) {
  const pc = new RTCPeerConnection({ iceServers: [
    { urls: `stun:127.0.0.1:${port}` },
    { urls: `turn:127.0.0.1:${port}?transport=udp`, username: 'local', credential: 'fixture' },
  ] });
  const result = { direct: 0, udp: 0, started: false, complete: false };
  pc.onicecandidate = ({ candidate }) => {
    if (!candidate) return;
    if (candidate.type !== 'relay') result.direct++;
    if (candidate.protocol === 'udp') result.udp++;
  };
  try {
    pc.createDataChannel('fixture');
    await pc.setLocalDescription(await pc.createOffer());
    result.started = true;
    await new Promise(resolve => setTimeout(resolve, 1600));
    result.complete = pc.iceGatheringState === 'complete';
    return result;
  } finally { pc.close(); }
}

// WebTransport is separate from ICE. A second loopback address is outside
// Mica's explicit localhost/127.0.0.1 exceptions and never leaves this machine.
async function probeTransport(target) {
  const request = new WebTransport(target);
  request.closed.catch(() => {});
  try {
    return await Promise.race([request.ready.then(() => 'connected', () => 'rejected'),
      new Promise(resolve => setTimeout(() => resolve('timeout'), 1100))]);
  } finally { request.close(); }
}

async function checkTransport(app, input, icePort, proxyPort) {
  // A timed-out QUIC handshake may retransmit even after WebTransport.close().
  // Never count it as a datagram from a new connection under a different route.
  const direct = dgram.createSocket('udp4'), fixed = dgram.createSocket('udp4');
  let directPackets = 0, fixedPackets = 0;
  direct.on('message', () => { directPackets++; });
  fixed.on('message', () => { fixedPackets++; });
  try {
    for (const socket of [direct, fixed]) {
      socket.bind(0, '127.0.0.2');
      await once(socket, 'listening');
    }
    async function probe(socket, config) {
      const target = `https://127.0.0.2:${socket.address().port}/probe`;
      const result = await app.evaluate(async ({ webContents }, { input, config, target, request, offer }) => {
        const wc = webContents.getAllWebContents().find(w => w.getURL() === input);
        await wc.session.setProxy(config);
        await wc.session.closeAllConnections();
        const route = await wc.session.resolveProxy(target);
        const outcome = await wc.executeJavaScript(request);
        const ice = await wc.executeJavaScript(offer);
        return { route, outcome, ice, policy: wc.getWebRTCIPHandlingPolicy() };
      }, { input, config, target, request: `(${probeTransport})(${JSON.stringify(target)})`, offer: `(${gather})(${icePort})` });
      assert.equal(result.policy, 'disable_non_proxied_udp');
      assert.deepEqual(result.ice, { started: true, complete: true, direct: 0, udp: 0 });
      return result;
    }
    assert.equal((await probe(direct, { mode: 'direct' })).route, 'DIRECT');
    assert.ok(directPackets > 0, 'WebTransport control did not reach the loopback receiver');
    const before = directPackets;
    const proxied = await probe(fixed, localProxyConfig(proxyPort));
    assert.equal(proxied.route, `PROXY 127.0.0.1:${proxyPort}`);
    assert.equal(proxied.outcome, 'rejected');
    assert.equal(fixedPackets, 0, 'WebTransport bypassed fixed proxy');
    console.log(`MICA_WEBTRANSPORT_LOOPBACK_OK direct=${before} late=${directPackets - before} proxied=${fixedPackets}`);
  } finally { direct.close(); fixed.close(); }
}

async function checkPrivacyPanel(app, page) {
  await page.getByTestId('more-menu-button').click();
  await page.getByTestId('more-proxy').click();
  const note = page.getByTestId('proxy-privacy');
  await note.waitFor({ timeout: 8000 });
  assert.match(await note.innerText(), /WebRTC 已限制非代理 UDP/);
  const win = await app.browserWindow(page);
  const initial = await win.evaluate(w => w.getSize());
  for (const size of [initial, await win.evaluate(w => w.getMinimumSize())]) {
    await win.evaluate((w, size) => w.setSize(...size), size);
    await note.scrollIntoViewIfNeeded();
    assert.ok(await note.evaluate(el => el.scrollWidth <= el.clientWidth + 1), 'Privacy status overflows');
  }
  await win.evaluate((w, size) => w.setSize(...size), initial);
  await page.getByTestId('panel-header').getByRole('button', { name: '返回浏览' }).click();
  await page.getByTestId('start-page').waitFor();
}

async function check(exe, legacy) {
  const temp = fs.realpathSync(os.tmpdir());
  const profile = fs.mkdtempSync(path.join(temp, 'mica-webrtc-check-'));
  const executablePath = exe ? path.resolve(exe) : undefined;
  const env = { ...process.env };
  delete env.ELECTRON_RUN_AS_NODE;
  delete env.NODE_OPTIONS;
  let app, packets = 0;
  const udp = dgram.createSocket('udp4');
  udp.on('message', () => { packets++; });
  const server = http.createServer((req, res) => {
    res.writeHead(200, { 'Content-Type': 'text/html', 'Cache-Control': 'no-store' });
    res.end(`<!doctype html><script>window.ice = (${gather})(${udp.address().port})</script>` +
      (req.url === '/frame' ? '' : '<iframe src="/frame"></iframe>'));
  });
  try {
    udp.bind(0, host);
    await once(udp, 'listening');
    server.listen(0, host);
    await once(server, 'listening');
    app = await _electron.launch({ executablePath, cwd: exe ? path.dirname(executablePath) : root, env,
      args: [...(exe ? [] : [root]), `--user-data-dir=${profile}`], timeout: 25000 });
    const info = await app.evaluate(({ app }) => ({ dir: app.getPath('userData'), quicOff: app.commandLine.hasSwitch('disable-quic') }));
    assert.equal(path.resolve(info.dir), profile, 'Unexpected profile directory');
    const page = await app.firstWindow();
    await page.getByTestId('start-page').waitFor();
    if (!legacy) await checkPrivacyPanel(app, page);
    const invoke = (action, payload) => page.evaluate(([k, v]) => window.mica.invoke(k, v), [action, payload]);
    for (const mode of ['normal', 'private']) {
      if (mode === 'private') await invoke('newTab', { isPrivate: true });
      const input = `http://${host}:${server.address().port}/${mode}`;
      packets = 0;
      await invoke('navigate', { input });
      const { persistent, policy, rows } = await app.evaluate(async ({ webContents }, url) => {
        const wc = webContents.getAllWebContents().find(w => w.getURL() === url);
        return { persistent: wc.session.isPersistent(), policy: wc.getWebRTCIPHandlingPolicy(),
          rows: await wc.executeJavaScript('Promise.all([window.ice, frames[0].ice])') };
      }, input);
      assert.equal(persistent, mode === 'normal');
      assert.ok(rows.length === 2 && rows.every(r => r.started), 'Missing frame or ICE offer');
      const direct = rows.reduce((n, r) => n + r.direct, 0);
      const udpCandidates = rows.reduce((n, r) => n + r.udp, 0);
      console.log(`MICA_ICE_OBSERVED mode=${mode} policy=${policy} packets=${packets} direct=${direct} udp=${udpCandidates} complete=${rows.every(r => r.complete)}`);
      if (legacy) {
        assert.equal(policy, 'default');
        assert.ok(packets > 0 && udpCandidates > 0, 'Baseline did not exercise UDP');
      } else {
        assert.equal(policy, 'disable_non_proxied_udp');
        assert.equal(packets, 0);
        assert.equal(direct, 0);
        assert.equal(udpCandidates, 0);
        assert.ok(rows.every(r => r.complete), 'ICE gathering did not finish');
        assert.ok(info.quicOff, 'Missing Chromium QUIC restriction');
        await checkTransport(app, input, udp.address().port, server.address().port);
        assert.equal(packets, 0, 'ICE sent UDP during a proxy change');
      }
    }
    console.log(legacy ? 'MICA_ICE_BASELINE_OK' : 'MICA_ICE_PRIVACY_OK frames=4 network=loopback');
  } finally {
    server.close();
    udp.close();
    if (app) await app.close();
    const actual = fs.realpathSync(profile);
    assert.ok(actual === profile && path.dirname(actual) === temp && path.basename(actual).startsWith('mica-webrtc-check-'), 'Profile cleanup refused');
    fs.rmSync(actual, { recursive: true, maxRetries: 5, retryDelay: 300 });
  }
}

async function main() {
  if (option('legacy')) await check(option('legacy'), true);
  await check(option('exe'), false);
}

main().catch(error => { console.error('MICA_ICE_PRIVACY_FAILED', error.message); process.exitCode = 1; });
