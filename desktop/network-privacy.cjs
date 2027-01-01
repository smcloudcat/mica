const { dnsServers, IP_DOH_BOOTSTRAP } = require('../shared/core.cjs');

const WEBRTC_POLICY = 'disable_non_proxied_udp';
const WEBRTC_ERROR = '无法启用 WebRTC 直连保护，已停止加载网页';
const NETWORK_BLOCKED = '代理保护已拦截请求，请重新连接或明确恢复直连';
const PROXY_PORT = 17890;
// The request filter is the primary barrier. This separate, unusable route also
// covers speculative connections and never reuses a departed core's listener.
const BLOCKED_ROUTE = Object.freeze({
  mode: 'fixed_servers', proxyRules: 'http://127.0.0.1:1', proxyBypassRules: '<-loopback>',
});

// A single fixed HTTP proxy also covers schemes outside Chromium's per-scheme
// mapping. Keep the existing localhost exceptions without a DIRECT fallback.
function localProxyConfig(port) {
  return {
    mode: 'fixed_servers',
    proxyRules: `http://127.0.0.1:${port}`,
    proxyBypassRules: '<-loopback>;localhost;127.0.0.1',
  };
}

// Do not publish a view or load its first document until Chromium confirms the policy.
function protectWebRTC(wc) {
  try {
    wc.setWebRTCIPHandlingPolicy(WEBRTC_POLICY);
    if (wc.getWebRTCIPHandlingPolicy() === WEBRTC_POLICY) return;
  } catch { /* A missing or failed native policy must also block navigation. */ }
  wc.close({ waitForBeforeUnload: false });
  throw new Error(WEBRTC_ERROR);
}

function proxyDns(servers, strict) {
  if (!strict) return servers;
  const encrypted = dnsServers(servers).filter(server => server.startsWith('https://'));
  return (encrypted.length ? encrypted : IP_DOH_BOOTSTRAP).join(',');
}

// IP literals avoid a bootstrap lookup of the DoH server itself. Chromium's
// resolver is app-wide, so restore its defaults on an explicit disconnect.
function resolverOptions(strict) {
  return strict ? { enableBuiltInResolver: true, secureDnsMode: 'secure', secureDnsServers: [...IP_DOH_BOOTSTRAP] }
    : { secureDnsMode: 'automatic', secureDnsServers: [] };
}

async function lookupProxyHost(ses, host) {
  try {
    const { endpoints } = await ses.resolveHost(host, {
      source: 'dns', secureDnsPolicy: 'allow', cacheUsage: 'disallowed',
    });
    if (!endpoints.length) throw new Error();
    return endpoints.map(({ address, family }) => ({ address, family: family === 'ipv6' ? 6 : 4 }));
  } catch { throw new Error('节点加密 DNS 解析失败，未回退到系统 DNS'); }
}

async function routeMatches(ses, port) {
  const expected = `PROXY 127.0.0.1:${port}`;
  try {
    const routes = await Promise.all(['http', 'https', 'ws', 'wss'].map(scheme =>
      ses.resolveProxy(`${scheme}://route.mica.invalid/`)));
    return routes.every(route => route === expected);
  } catch { return false; }
}

function inspectWebRTC(tabs) {
  let pages = 0;
  for (const tab of tabs) {
    if (tab.error === WEBRTC_ERROR) return 'failed';
    const wc = tab.view?.webContents;
    if (!wc || wc.isDestroyed() || tab.url === 'mica://newtab') continue;
    try {
      if (wc.getWebRTCIPHandlingPolicy() !== WEBRTC_POLICY) return 'failed';
      pages++;
    } catch { return 'failed'; }
  }
  return pages ? 'restricted' : 'idle';
}

module.exports = { WEBRTC_POLICY, WEBRTC_ERROR, NETWORK_BLOCKED, PROXY_PORT, BLOCKED_ROUTE,
  localProxyConfig, protectWebRTC, proxyDns, resolverOptions, lookupProxyHost, routeMatches, inspectWebRTC };
