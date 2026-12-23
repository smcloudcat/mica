const net = require("node:net");
const { publicAddress, publicHostname } = require("./core.cjs");

const MAX_USER_SCRIPTS = 50;
const MAX_USER_SCRIPT_BYTES = 256 * 1024;
const MAX_USER_SCRIPT_METADATA_BYTES = 16 * 1024;
const MAX_USER_SCRIPT_STORAGE_BYTES = 16 * 1024 * 1024;
const MAX_USER_SCRIPT_PATTERNS = 64;
const MAX_USER_SCRIPT_PATTERN_LENGTH = 512;
const USER_SCRIPT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const METADATA_KEYS = new Set([
  "name", "version", "description", "namespace", "match", "exclude-match",
  "grant", "run-at", "noframes",
]);
const LOCAL_SUFFIXES = [
  "localhost", "local", "internal", "home", "lan", "localdomain",
  "appassets.androidplatform.net",
];
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
const BIDI_CONTROL = /[\u202a-\u202e\u2066-\u2069]/;

function dnsHostname(host) {
  return (
    host.length <= 253 &&
    host.includes(".") &&
    host.split(".").every((label) =>
      /^[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?$/i.test(label),
    )
  );
}

function parseMatchPattern(value) {
  if (
    typeof value !== "string" || !value ||
    value.length > MAX_USER_SCRIPT_PATTERN_LENGTH ||
    /[\s\\#]/u.test(value) || CONTROL.test(value) || BIDI_CONTROL.test(value)
  ) throw new Error("用户脚本匹配规则为空、过长或包含不支持的字符");
  const parts = /^(http|https|\*):\/\/([^/]+)(\/.*)$/.exec(value);
  if (!parts) throw new Error("匹配规则仅支持 http／https／*、主机和 / 开头的路径");
  const host = parts[2].toLowerCase();
  const suffix = host.startsWith("*.") ? host.slice(2) : host;
  if (host !== "*" && !dnsHostname(suffix))
    throw new Error("匹配规则主机须为带点的 ASCII 域名、*.域名或 *，不能包含端口或凭据");
  return { scheme: parts[1], host, path: parts[3] };
}

function parseUserScript(source) {
  if (typeof source !== "string" || !source ||
      Buffer.byteLength(source, "utf8") > MAX_USER_SCRIPT_BYTES)
    throw new Error("用户脚本须为不超过 256 KiB 的 UTF-8 文本");
  if (/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?:^|[^\uD800-\uDBFF])[\uDC00-\uDFFF]/.test(source))
    throw new Error("用户脚本包含无效的 Unicode 字符");
  const metadata = Object.create(null);
  const matches = [];
  const excludeMatches = [];
  let started = false;
  let ended = false;
  let bytes = 0;
  for (const part of source.matchAll(/([^\r\n]*)(\r\n|\n|\r|$)/g)) {
    const raw = part[1];
    bytes += Buffer.byteLength(raw, "utf8");
    if (bytes > MAX_USER_SCRIPT_METADATA_BYTES)
      throw new Error("用户脚本元数据须在文件开头 16 KiB 内结束");
    const line = (part.index === 0 && raw.startsWith("\uFEFF") ? raw.slice(1) : raw);
    if (line.includes("\uFEFF")) throw new Error("BOM 仅可出现在用户脚本文件开头");
    const trimmed = line.trim();
    if (!started) {
      if (!trimmed) {
        bytes += Buffer.byteLength(part[2], "utf8");
        continue;
      }
      if (trimmed !== "// ==UserScript==")
        throw new Error("用户脚本首个非空白行必须是 // ==UserScript==");
      started = true;
    } else {
      if (trimmed === "// ==/UserScript==") {
        ended = true;
        break;
      }
      if (trimmed) {
        if (!trimmed.startsWith("//")) throw new Error("用户脚本元数据每行必须是 // 注释");
        const comment = trimmed.slice(2).trim();
        if (comment) {
          const entry = /^@([A-Za-z][A-Za-z0-9-]*)(?:[ \t]+(.*))?$/.exec(comment);
          if (!entry || !METADATA_KEYS.has(entry[1]))
            throw new Error(entry ? `不支持用户脚本元数据 @${entry[1]}` : "不支持的用户脚本元数据注释");
          const key = entry[1];
          const value = (entry[2] || "").trim();
          if (CONTROL.test(value) || BIDI_CONTROL.test(value))
            throw new Error("用户脚本元数据不能包含控制字符或双向文本控制符");
          if (key === "match" || key === "exclude-match") {
            const list = key === "match" ? matches : excludeMatches;
            if (list.length >= MAX_USER_SCRIPT_PATTERNS)
              throw new Error("@match 和 @exclude-match 各最多 64 条");
            parseMatchPattern(value);
            list.push(value);
          } else {
            if (Object.hasOwn(metadata, key)) throw new Error(`用户脚本元数据 @${key} 不能重复`);
            metadata[key] = value;
          }
        }
      }
    }
    bytes += Buffer.byteLength(part[2], "utf8");
  }
  if (!started || !ended) throw new Error("缺少完整的用户脚本元数据块");
  if (!metadata.name || metadata.name.length > 120)
    throw new Error("用户脚本必须有一个非空且不超过 120 字符的 @name");
  if (Object.hasOwn(metadata, "version") && (!metadata.version || metadata.version.length > 64))
    throw new Error("@version 须为 1–64 字符");
  if ((metadata.description || "").length > 500) throw new Error("@description 最多 500 字符");
  if ((metadata.namespace || "").length > 200) throw new Error("@namespace 最多 200 字符");
  if (!matches.length) throw new Error("用户脚本必须包含 1–64 条 @match");
  if (Object.hasOwn(metadata, "grant") && metadata.grant !== "none")
    throw new Error("仅支持无特权脚本：@grant 必须为 none 或省略");
  if (Object.hasOwn(metadata, "run-at") && !["document-end", "document-idle"].includes(metadata["run-at"]))
    throw new Error("@run-at 仅支持 document-end 或 document-idle，均在页面加载后执行");
  if (Object.hasOwn(metadata, "noframes") && metadata.noframes !== "")
    throw new Error("@noframes 不能带值；所有用户脚本均只在顶层网页运行");
  return {
    name: metadata.name,
    version: metadata.version || "1.0",
    description: metadata.description || "",
    matches,
    excludeMatches,
    source,
  };
}

// This is a syntactic destination boundary, not a DNS resolution or a network sandbox.
function userScriptUrl(value) {
  if (typeof value !== "string" || !value || value.length > 8192 ||
      /[\s\\]/u.test(value) || CONTROL.test(value)) return null;
  try {
    const url = new URL(value);
    if (!["http:", "https:"].includes(url.protocol) || url.username || url.password) return null;
    const host = url.hostname.toLowerCase().replace(/^\[|\]$/g, "");
    if (LOCAL_SUFFIXES.some((suffix) => host === suffix || host.endsWith(`.${suffix}`))) return null;
    if (!publicHostname(host)) return null;
    if (net.isIP(host) ? !publicAddress(host) : !dnsHostname(host)) return null;
    return url;
  } catch { return null; }
}

// Only '*' is special; regex punctuation is compared literally, without a backtracking regex.
function globMatches(pattern, value) {
  let p = 0, v = 0, star = -1, retry = 0;
  while (v < value.length) {
    if (pattern[p] === "*") { star = p++; retry = v; }
    else if (p < pattern.length && pattern[p] === value[v]) { p++; v++; }
    else if (star >= 0) { p = star + 1; v = ++retry; }
    else return false;
  }
  while (pattern[p] === "*") p++;
  return p === pattern.length;
}

function patternMatches(pattern, url) {
  const parts = parseMatchPattern(pattern);
  if (parts.scheme !== "*" && `${parts.scheme}:` !== url.protocol) return false;
  const host = url.hostname.toLowerCase();
  if (parts.host.startsWith("*.")) {
    const suffix = parts.host.slice(2);
    if (host !== suffix && !host.endsWith(`.${suffix}`)) return false;
  } else if (parts.host !== "*" && parts.host !== host) return false;
  return globMatches(parts.path, url.pathname + url.search);
}

function matchesUserScript(script, value) {
  const url = userScriptUrl(value);
  if (!url || !script || !Array.isArray(script.matches) || !script.matches.length ||
      script.matches.length > MAX_USER_SCRIPT_PATTERNS || !Array.isArray(script.excludeMatches) ||
      script.excludeMatches.length > MAX_USER_SCRIPT_PATTERNS) return false;
  try {
    // Validate every pattern, even if an earlier one matches.
    script.matches.forEach(parseMatchPattern);
    script.excludeMatches.forEach(parseMatchPattern);
    return script.matches.some((pattern) => patternMatches(pattern, url)) &&
      !script.excludeMatches.some((pattern) => patternMatches(pattern, url));
  } catch { return false; }
}

function scriptJson(value) {
  return JSON.stringify(value).replace(/[<\u2028\u2029]/g, (ch) =>
    `\\u${ch.charCodeAt(0).toString(16).padStart(4, "0")}`,
  );
}

function buildUserScriptInjection(script, value) {
  if (!script || typeof script.id !== "string" || !USER_SCRIPT_ID.test(script.id))
    throw new Error("用户脚本 ID 必须为随机 UUIDv4");
  const parsed = parseUserScript(script.source);
  const url = userScriptUrl(value);
  if (script.enabled !== true || !url || !matchesUserScript(parsed, url.href)) return "";
  const key = `__mica_userscript_${script.id}`;
  // Source stays inside a JSON string until all guards pass. A malformed/hostile source cannot
  // close the runner's lexical wrapper or acquire any native/preload closure.
  return `(() => { try {
    if (window.top !== window.self || window.location.href !== ${scriptJson(url.href)} || document.readyState !== "complete") return "skipped";
    const key = ${scriptJson(key)};
    if (Object.prototype.hasOwnProperty.call(document, key)) return "skipped";
    Object.defineProperty(document, key, { value: true, enumerable: false, writable: false, configurable: false });
    try {
      const result = (new Function(${scriptJson(parsed.source)})).call(window);
      if (result && typeof result.then === "function") Promise.resolve(result).catch(() => {});
      return "executed";
    } catch { return "failed"; }
  } catch { return "skipped"; } })()`;
}

module.exports = {
  parseUserScript,
  matchesUserScript,
  buildUserScriptInjection,
  MAX_USER_SCRIPTS,
  MAX_USER_SCRIPT_BYTES,
  MAX_USER_SCRIPT_METADATA_BYTES,
  MAX_USER_SCRIPT_STORAGE_BYTES,
  MAX_USER_SCRIPT_PATTERNS,
  MAX_USER_SCRIPT_PATTERN_LENGTH,
  USER_SCRIPT_ID,
};
