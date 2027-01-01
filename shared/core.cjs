const path = require("node:path");
const net = require("node:net");
function publicAddress(value) {
  let ip = String(value)
    .toLowerCase()
    .replace(/^\[|\]$/g, "");
  if (ip.startsWith("::ffff:")) ip = ip.slice(7);
  if (net.isIP(ip) === 4) {
    const p = ip.split(".").map(Number);
    return !(
      p[0] === 0 ||
      p[0] === 10 ||
      p[0] === 127 ||
      p[0] >= 224 ||
      (p[0] === 169 && p[1] === 254) ||
      (p[0] === 172 && p[1] >= 16 && p[1] <= 31) ||
      (p[0] === 192 && (p[1] === 168 || p[1] === 0 || p[1] === 2)) ||
      (p[0] === 100 && p[1] >= 64 && p[1] <= 127) ||
      (p[0] === 198 &&
        (p[1] === 18 || p[1] === 19 || (p[1] === 51 && p[2] === 100))) ||
      (p[0] === 203 && p[1] === 0 && p[2] === 113)
    );
  }
  if (net.isIP(ip) === 6)
    return (
      /^2[0-9a-f]{3}:/.test(ip) &&
      !ip.startsWith("2001:db8:") &&
      !ip.startsWith("2001:0:") &&
      !ip.startsWith("2002:")
    );
  return false;
}
function publicHostname(value) {
  const host = String(value)
    .toLowerCase()
    .replace(/^\[|\]$/g, "");
  if (net.isIP(host)) return publicAddress(host);
  return (
    host.includes(".") &&
    /^[a-z0-9.-]{1,253}$/.test(host) &&
    !host.endsWith(".local") &&
    !host.endsWith(".localhost") &&
    !host.endsWith(".internal") &&
    !host.endsWith(".home") &&
    !host.endsWith(".lan")
  );
}
const YAML = require("js-yaml");
const NODE_TYPES = new Set([
  "ss",
  "vmess",
  "vless",
  "trojan",
  "socks5",
  "http",
  "hysteria2",
  "tuic",
]);
const FIELDS = new Set([
  "name",
  "type",
  "server",
  "port",
  "cipher",
  "password",
  "uuid",
  "alterId",
  "udp",
  "tls",
  "servername",
  "sni",
  "network",
  "ws-opts",
  "grpc-opts",
  "http-opts",
  "h2-opts",
  "reality-opts",
  "client-fingerprint",
  "fingerprint",
  "alpn",
  "flow",
  "username",
  "obfs",
  "obfs-password",
  "up",
  "down",
  "ports",
  "hop-interval",
  "congestion-controller",
  "udp-relay-mode",
  "reduce-rtt",
  "disable-sni",
  "fast-open",
  "heartbeat-interval",
  "request-timeout",
  "max-udp-relay-packet-size",
]);
function searchTemplate(value) {
  if (typeof value !== "string") throw new Error("搜索模板必须为文本");
  const template = value.trim();
  if (!template || template.length > 2048) throw new Error("搜索模板为空或过长");
  if (/[\u0000-\u001f\u007f]/.test(template)) throw new Error("搜索模板包含无效字符");
  if (template.split("%s").length !== 2)
    throw new Error("搜索模板必须包含且仅包含一个 %s 占位符");
  const probe = template.replace("%s", "mica");
  let first, second;
  try {
    first = new URL(probe);
    second = new URL(template.replace("%s", "mica-test"));
  } catch {
    throw new Error("搜索模板不是有效的网址");
  }
  if (
    !["https:", "http:"].includes(first.protocol) ||
    !first.hostname ||
    first.username ||
    first.password ||
    first.origin !== second.origin
  )
    throw new Error("搜索模板只允许不含用户名密码的 HTTP／HTTPS 地址，且 %s 不能位于域名中");
  return template;
}
const ENGINE_PREFIXES = {
  "@bing": "bing",
  "@ddg": "duckduckgo",
  "@duckduckgo": "duckduckgo",
  "@google": "google",
};
function enginePrefix(value) {
  const text = String(value ?? "").trim();
  const match = /^(@[a-z]+)\s+([\s\S]+)$/i.exec(text);
  if (!match) return null;
  const engine = ENGINE_PREFIXES[match[1].toLowerCase()];
  if (!engine) return null;
  const query = match[2].trim();
  if (!query || query.length > 8192) return null;
  return { engine, query };
}
function searchUrl(value, engine = "bing", template = "") {
  const prefixed = enginePrefix(value);
  if (prefixed) {
    value = prefixed.query;
    engine = prefixed.engine;
    template = "";
  }
  if (engine === "custom") {
    if (typeof template !== "string" || !template.trim())
      throw new Error("请先在设置中填写自定义搜索模板");
    return searchTemplate(template).replace("%s", encodeURIComponent(value));
  }
  const base =
    engine === "duckduckgo"
      ? "https://duckduckgo.com/?q="
      : engine === "google"
        ? "https://www.google.com/search?q="
        : "https://www.bing.com/search?q=";
  return base + encodeURIComponent(value);
}
function isAddressInput(value) {
  const v = String(value ?? "").trim();
  if (!v || v.length > 8192) return false;
  if (v === "mica://newtab") return true;
  if (
    /^(?:localhost|127(?:\.\d{1,3}){3}|\[[\da-f:]+\]|[^\s/:?#]+\.[^\s/:?#]+):\d+(?:[/?#]|$)/i.test(
      v,
    )
  )
    return true;
  if (/^[a-z][a-z\d+.-]*:/i.test(v)) return true;
  return /^(localhost|\[[\da-f:]+\]|[^\s/]+\.[^\s/]+)(:\d+)?([/?#]|$)/i.test(v);
}
function normalizeUrl(input, searchEngine = "bing", searchTemplateValue = "") {
  const value = String(input ?? "").trim();
  if (!value || value.length > 8192) throw new Error("网址为空或过长");
  if (value === "mica://newtab") return value;
  let candidate = value;
  if (
    /^(?:localhost|127(?:\.\d{1,3}){3}|\[[\da-f:]+\]|[^\s/:?#]+\.[^\s/:?#]+):\d+(?:[/?#]|$)/i.test(
      candidate,
    )
  ) {
    candidate = `https://${candidate}`;
  } else if (!/^[a-z][a-z\d+.-]*:/i.test(candidate)) {
    candidate = isAddressInput(candidate)
      ? `https://${candidate}`
      : searchUrl(value, searchEngine, searchTemplateValue);
  }
  const url = new URL(candidate);
  if (
    !["https:", "http:"].includes(url.protocol) ||
    !url.hostname ||
    url.username ||
    url.password
  )
    throw new Error("只允许 HTTP／HTTPS 网页，不支持脚本或本地文件地址");
  return url.href;
}
const EXTERNAL_SCHEME_DENY = new Set([
  "javascript", "vbscript", "data", "file", "blob", "filesystem", "about",
  "chrome", "chrome-extension", "edge", "view-source", "devtools", "ws", "wss",
  "http", "https", "mica", "intent",
]);
// Custom application schemes (magpie:, mailto:, slack:, ...) that a confirmed
// user gesture may hand to the OS. Never returns internal or executable-file URLs.
function externalSchemeUrl(value) {
  if (typeof value !== "string" || !value || value.length > 8192 || /[\s\u0000-\u001f\u007f-\u009f]/.test(value)) return null;
  const match = /^([a-z][a-z\d+.-]*):/i.exec(value);
  if (!match) return null;
  const scheme = match[1].toLowerCase();
  if (EXTERNAL_SCHEME_DENY.has(scheme) || !value.slice(match[0].length)) return null;
  return value;
}
function isClipboardWritePermission(permission) {
  return permission === "clipboard-write" || permission === "clipboard-sanitized-write";
}
function httpUrl(value, httpsOnly = false) {
  const url = new URL(String(value));
  if (
    !(httpsOnly ? ["https:"] : ["http:", "https:"]).includes(url.protocol) ||
    url.username ||
    url.password ||
    !url.hostname
  )
    throw new Error(
      httpsOnly
        ? "请使用不包含用户名／密码的 HTTPS 地址"
        : "请输入有效的 HTTP／HTTPS 链接",
    );
  if (url.href.length > 8192) throw new Error("链接过长");
  return url.href;
}
function safeFilename(value) {
  const name = path.posix
    .basename(String(value || "download").replaceAll("\\", "/"))
    .replace(/^[a-z]:/i, '')
    .replace(/[<>:"/\\|?*\u0000-\u001f]/g, "_")
    .replace(/[. ]+$/g, "")
    .slice(0, 160);
  if (!name || /^(con|prn|aux|nul|com[1-9]|lpt[1-9])(\.|$)/i.test(name))
    return `download-${Date.now()}`;
  return name;
}
function loadProfileNodes(text) {
  if (typeof text !== "string" || Buffer.byteLength(text) > 2 * 1024 * 1024)
    throw new Error("订阅须小于 2 MB");
  if (/(^|\s)[&*][\w-]+/.test(text))
    throw new Error("为防止别名展开，不接受 YAML 锚点／别名；请使用纯节点订阅");
  let config;
  try { config = YAML.load(text, { schema: YAML.JSON_SCHEMA, json: false }); }
  catch { throw new Error("Clash YAML 格式不正确或包含不安全结构"); }
  if (
    !config ||
    !Array.isArray(config.proxies) ||
    !config.proxies.length ||
    config.proxies.length > 3000
  )
    throw new Error(
      "订阅需包含 1–3000 个 proxies 节点；暂不支持仅含 proxy-providers 的订阅",
    );
  return config.proxies;
}
function sanitizeProfileNodes(proxies) {
  const names = new Set(["DIRECT", "REJECT", "Mica", "GLOBAL"]);
  return proxies.map((raw) => {
    if (!raw || typeof raw !== "object" || !NODE_TYPES.has(raw.type))
      throw new Error("包含暂不支持的节点类型");
    const name = String(raw.name || "").trim();
    if (
      !name ||
      name.length > 150 ||
      names.has(name) ||
      /[\r\n\u0000]/.test(name)
    )
      throw new Error("节点名称为空、重复或为保留名称");
    if (
      typeof raw.server !== "string" ||
      /[\s/\u0000]/.test(raw.server) ||
      !raw.server ||
      !Number.isInteger(raw.port) ||
      raw.port < 1 ||
      raw.port > 65535
    )
      throw new Error("节点服务器或端口无效");
    if (!publicHostname(raw.server))
      throw new Error("节点不能指向本机、私有或保留网络");
    names.add(name);
    const node = Object.fromEntries(
      Object.entries(raw).filter(([key]) => FIELDS.has(key)),
    );
    node.name = name;
    if (raw["skip-cert-verify"] === true || raw["skip-cert-verify"] === "true")
      throw new Error("不接受关闭证书校验的节点，请修复订阅证书配置");
    if (raw["skip-cert-verify"] !== undefined && typeof raw["skip-cert-verify"] !== "boolean")
      throw new Error("节点证书校验选项必须为布尔值");
    node["skip-cert-verify"] = false;
    return node;
  });
}
function parseProfile(text) { return sanitizeProfileNodes(loadProfileNodes(text)); }
function parseProfileImport(text) {
  const raw = loadProfileNodes(text);
  const candidates = raw.filter((node) => node?.["skip-cert-verify"] !== true && node?.["skip-cert-verify"] !== "true");
  const excludedUnsafeTls = raw.length - candidates.length;
  if (!candidates.length) throw new Error("订阅中的节点均要求关闭证书校验，已全部拒绝；请修复节点证书配置");
  return { nodes: sanitizeProfileNodes(candidates), excludedUnsafeTls };
}
const IP_DOH_BOOTSTRAP = Object.freeze(["https://223.5.5.5/dns-query", "https://1.12.12.12/dns-query"]);
function dnsServers(value) {
  if (value === undefined || value === null || value === "") return [];
  if (typeof value !== "string" || value.length > 500) throw new Error("自定义 DNS 地址无效");
  const parts = value.split(/[,，\s]+/).filter(Boolean);
  if (parts.length > 3) throw new Error("自定义 DNS 最多 3 个地址");
  const seen = new Set();
  for (const raw of parts) {
    let normalized = "";
    const lower = raw.toLowerCase();
    if (lower.startsWith("https://")) {
      let u;
      try { u = new URL(raw); } catch { throw new Error("自定义 DoH 地址无效"); }
      const host = u.hostname.replace(/^\[|\]$/g, "").toLowerCase();
      if (u.protocol !== "https:" || u.username || u.password || u.hash || u.search || (u.port && Number(u.port) < 1))
        throw new Error("DoH 地址必须是不含账号、查询参数或锚点的 HTTPS 地址");
      if (!publicHostname(host)) throw new Error("自定义 DNS 只能使用公网地址或公网域名");
      u.pathname = !u.pathname || u.pathname === "/" ? "/dns-query" : u.pathname;
      normalized = u.origin + u.pathname;
    } else if (lower.startsWith("tcp://")) {
      let u;
      try { u = new URL(raw); } catch { throw new Error("自定义 TCP DNS 地址无效"); }
      const host = u.hostname.replace(/^\[|\]$/g, "").toLowerCase();
      if (u.protocol !== "tcp:" || u.username || u.password || u.hash || u.search || (u.pathname && u.pathname !== "/") || !net.isIP(host) || !publicAddress(host) || host.startsWith("::ffff:"))
        throw new Error("TCP DNS 只能填写公网 IP，如 tcp://223.5.5.5");
      normalized = `tcp://${net.isIP(host) === 6 ? `[${host}]` : host}:${u.port || "53"}`;
    } else {
      const ip = lower.replace(/^\[|\]$/g, "");
      if (!net.isIP(ip) || !publicAddress(ip) || ip.startsWith("::ffff:"))
        throw new Error("自定义 DNS 只能填写公网 IPv4／IPv6 地址或 https:// 加密 DNS 地址");
      normalized = ip;
    }
    if (seen.has(normalized)) throw new Error("自定义 DNS 地址重复");
    seen.add(normalized);
  }
  return [...seen];
}
function plainDnsServers(value) {
  return dnsServers(value).filter((entry) => net.isIP(entry) !== 0);
}
function mihomoDns(servers) {
  const list = dnsServers(Array.isArray(servers) ? servers.join(",") : servers).map(
    (entry) => (net.isIP(entry) === 6 ? `[${entry}]` : entry),
  );
  if (!list.length) return { enable: false };
  return {
    enable: true,
    "enhanced-mode": "normal",
    // Route DoH through the active proxy in rule mode (and direct in DNS-only mode).
    "respect-rules": true,
    nameserver: list,
    // IP-literal DoH bootstrap avoids resolving DoH hostnames over UDP 53, which
    // many networks block or hijack.
    "default-nameserver": [...IP_DOH_BOOTSTRAP],
    "proxy-server-nameserver": [...IP_DOH_BOOTSTRAP],
    "direct-nameserver": list,
    fallback: [],
    "use-hosts": false,
    ipv6: false,
  };
}
function runtimeConfig(nodes, port, controllerPort, secret, selected, dns = "") {
  return {
    "mixed-port": port,
    "allow-lan": false,
    "bind-address": "127.0.0.1",
    mode: "rule",
    "log-level": "silent",
    ipv6: false,
    "external-controller": `127.0.0.1:${controllerPort}`,
    secret,
    "external-ui": "",
    "unified-delay": true,
    tun: { enable: false },
    dns: mihomoDns(dns),
    profile: { "store-selected": false, "store-fake-ip": false },
    proxies: nodes,
    "proxy-groups": [
      {
        name: "Mica",
        type: "select",
        proxies: [
          selected && nodes.some((n) => n.name === selected)
            ? selected
            : nodes[0].name,
          ...nodes
            .map((n) => n.name)
            .filter(
              (n) =>
                n !==
                (selected && nodes.some((p) => p.name === selected)
                  ? selected
                  : nodes[0].name),
            ),
        ],
      },
    ],
    rules: ["MATCH,Mica"],
  };
}
function parseVersion(value) {
  if (typeof value !== "string" || value.length > 128) return null;
  const match = /^v?(0|[1-9]\d*)\.(0|[1-9]\d*)\.(0|[1-9]\d*)(?:-([0-9A-Za-z-]+(?:\.[0-9A-Za-z-]+)*))?$/.exec(value);
  if (!match || match[0] !== value) return null;
  const pre = match[4]?.split(".");
  if (pre?.some((part) => /^0\d+$/.test(part))) return null;
  return { numbers: match.slice(1, 4).map(BigInt), pre };
}
function compareVersions(a, b) {
  const aa = parseVersion(a), bb = parseVersion(b);
  if (!aa || !bb) throw new Error("版本号格式无效");
  for (let i = 0; i < 3; i++)
    if (aa.numbers[i] !== bb.numbers[i])
      return aa.numbers[i] > bb.numbers[i] ? 1 : -1;
  if (!aa.pre && !bb.pre) return 0;
  if (!aa.pre) return 1;
  if (!bb.pre) return -1;
  const x = aa.pre, y = bb.pre;
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    if (x[i] === y[i]) continue;
    if (x[i] === undefined) return -1;
    if (y[i] === undefined) return 1;
    const xn = /^\d+$/.test(x[i]), yn = /^\d+$/.test(y[i]);
    if (xn && yn) return BigInt(x[i]) > BigInt(y[i]) ? 1 : -1;
    if (xn !== yn) return xn ? -1 : 1;
    return x[i] > y[i] ? 1 : -1;
  }
  return 0;
}
function parseReleaseUpdate(data, current) {
  if (!data || typeof data !== "object" || Array.isArray(data))
    throw new Error("GitHub Release 响应格式无效");
  const version = parseVersion(data.tag_name);
  if (!version || version.pre || data.draft !== false || data.prerelease !== false)
    throw new Error("稳定更新通道只接受已公开的正式版本");
  const tag = data.tag_name;
  const base = "https://github.com/smcloudcat/mica/releases";
  const page = `${base}/tag/${encodeURIComponent(tag)}`;
  if (data.html_url !== page) throw new Error("GitHub Release 不是 Mica 官方发布页");
  const name = `Mica-${tag.replace(/^v/, "")}-Windows-x64-Setup.exe`;
  const url = `${base}/download/${encodeURIComponent(tag)}/${name}`;
  const asset = (Array.isArray(data.assets) ? data.assets : []).find((item) =>
    item && item.name === name && item.state === "uploaded" &&
    Number.isSafeInteger(item.size) && item.size > 0 && item.browser_download_url === url,
  );
  const newer = compareVersions(tag, current) > 0;
  return {
    available: newer && !!asset,
    version: tag,
    url: page,
    asset: asset ? { name, size: asset.size, url } : null,
    channel: "stable",
    message: !newer ? "当前已是最新正式版本" : asset
      ? `发现新版本 ${tag}；请在官方发布页核验后安装。`
      : `正式版本 ${tag} 暂未提供有效的 Windows x64 安装包。`,
    notes: String(data.body || "").slice(0, 8000),
  };
}
module.exports = {
  publicAddress,
  publicHostname,
  normalizeUrl,
  externalSchemeUrl,
  isClipboardWritePermission,
  isAddressInput,
  enginePrefix,
  searchTemplate,
  searchUrl,
  httpUrl,
  safeFilename,
  parseProfile,
  parseProfileImport,
  runtimeConfig,
  IP_DOH_BOOTSTRAP,
  dnsServers,
  plainDnsServers,
  mihomoDns,
  compareVersions,
  parseReleaseUpdate,
};
