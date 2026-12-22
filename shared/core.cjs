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
function normalizeUrl(input, searchEngine = "bing") {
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
    candidate =
      /^(localhost|\[[\da-f:]+\]|[^\s/]+\.[^\s/]+)(:\d+)?([/?#]|$)/i.test(
        candidate,
      )
        ? `https://${candidate}`
        : (searchEngine === "duckduckgo"
            ? "https://duckduckgo.com/?q="
            : "https://www.bing.com/search?q=") + encodeURIComponent(value);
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
function parseProfile(text) {
  if (typeof text !== "string" || Buffer.byteLength(text) > 2 * 1024 * 1024)
    throw new Error("订阅须小于 2 MB");
  if (/(^|\s)[&*][\w-]+/.test(text))
    throw new Error("为防止别名展开，不接受 YAML 锚点／别名；请使用纯节点订阅");
  const config = YAML.load(text, { schema: YAML.JSON_SCHEMA, json: false });
  if (
    !config ||
    !Array.isArray(config.proxies) ||
    !config.proxies.length ||
    config.proxies.length > 3000
  )
    throw new Error(
      "订阅需包含 1–3000 个 proxies 节点；暂不支持仅含 proxy-providers 或 Base64 链接的订阅",
    );
  const names = new Set(["DIRECT", "REJECT", "Mica", "GLOBAL"]);
  return config.proxies.map((raw) => {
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
    if (raw["skip-cert-verify"] === true)
      throw new Error("不接受关闭证书校验的节点，请修复订阅证书配置");
    node["skip-cert-verify"] = false;
    return node;
  });
}
function runtimeConfig(nodes, port, controllerPort, secret, selected) {
  return {
    "mixed-port": port,
    "allow-lan": false,
    "bind-address": "127.0.0.1",
    mode: "rule",
    "log-level": "warning",
    ipv6: false,
    "external-controller": `127.0.0.1:${controllerPort}`,
    secret,
    "external-ui": "",
    "unified-delay": true,
    tun: { enable: false },
    dns: { enable: false },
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
function compareVersions(a, b) {
  const parse = (v) => {
    const match = /^v?(\d+)\.(\d+)\.(\d+)(?:-([0-9A-Za-z.-]+))?$/.exec(
      String(v),
    );
    return match
      ? { numbers: match.slice(1, 4).map(Number), pre: match[4] }
      : null;
  };
  const aa = parse(a),
    bb = parse(b);
  if (!aa || !bb) throw new Error("版本号格式无效");
  for (let i = 0; i < 3; i++)
    if (aa.numbers[i] !== bb.numbers[i])
      return aa.numbers[i] > bb.numbers[i] ? 1 : -1;
  if (aa.pre === bb.pre) return 0;
  if (!aa.pre) return 1;
  if (!bb.pre) return -1;
  const x = aa.pre.split("."),
    y = bb.pre.split(".");
  for (let i = 0; i < Math.max(x.length, y.length); i++) {
    if (x[i] === y[i]) continue;
    if (x[i] === undefined) return -1;
    if (y[i] === undefined) return 1;
    if (/^\d+$/.test(x[i]) && /^\d+$/.test(y[i]))
      return Number(x[i]) > Number(y[i]) ? 1 : -1;
    if (/^\d+$/.test(x[i])) return -1;
    if (/^\d+$/.test(y[i])) return 1;
    return x[i] > y[i] ? 1 : -1;
  }
  return 0;
}
module.exports = {
  publicAddress,
  publicHostname,
  normalizeUrl,
  httpUrl,
  safeFilename,
  parseProfile,
  runtimeConfig,
  compareVersions,
};
