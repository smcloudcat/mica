const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const net = require("node:net");
const { publicAddress, publicHostname } = require("./core.cjs");

const MAX_USER_SCRIPTS = 50;
const MAX_USER_SCRIPT_BYTES = 256 * 1024;
const MAX_USER_SCRIPT_METADATA_BYTES = 16 * 1024;
const MAX_USER_SCRIPT_STORAGE_BYTES = 16 * 1024 * 1024;
const MAX_USER_SCRIPT_PATTERNS = 64;
const MAX_USER_SCRIPT_PATTERN_LENGTH = 512;
const MAX_USER_SCRIPT_VALUE_BYTES = 256 * 1024;
const MAX_USER_SCRIPT_VALUES_BYTES = 8 * 1024 * 1024;
const MAX_USER_SCRIPT_VALUE_KEYS = 256;
const MAX_USER_SCRIPT_VALUE_KEY_LENGTH = 128;
const MAX_USER_SCRIPT_REQUIRES = 6;
const MAX_USER_SCRIPT_REQUIRE_BYTES = 128 * 1024;
const MAX_USER_SCRIPT_REQUIRES_TOTAL = 256 * 1024;
const MAX_USER_SCRIPT_REQUIRE_URL = 1024;
const USER_SCRIPT_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/;
const RUNTIME_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/;
const SUPPORTED_GRANTS = [
  "GM_getValue", "GM_setValue", "GM_deleteValue",
  "GM_addStyle", "GM_addElement", "GM_registerMenuCommand",
];
const RUN_AT = ["document-start", "document-end", "document-idle"];
const METADATA_KEYS = new Set([
  "name", "version", "description", "namespace", "match", "exclude-match",
  "require", "grant", "run-at", "noframes",
]);
const LOCAL_SUFFIXES = [
  "localhost", "local", "internal", "home", "lan", "localdomain",
  "appassets.androidplatform.net",
];
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
const BIDI_CONTROL = /[\u202a-\u202e\u2066-\u2069]/;
const RUNTIME_SOURCE = fs.readFileSync(path.join(__dirname, "userscript-runtime.js"), "utf8").trim();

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

function validUnicode(value) {
  return !/[\uD800-\uDBFF](?![\uDC00-\uDFFF])|(?:^|[^\uD800-\uDBFF])[\uDC00-\uDFFF]/.test(value);
}

function parseUserScript(source) {
  if (typeof source !== "string" || !source ||
      Buffer.byteLength(source, "utf8") > MAX_USER_SCRIPT_BYTES)
    throw new Error("用户脚本须为不超过 256 KiB 的 UTF-8 文本");
  if (!validUnicode(source))
    throw new Error("用户脚本包含无效的 Unicode 字符");
  const metadata = Object.create(null);
  const matches = [];
  const excludeMatches = [];
  const requires = [];
  const grants = [];
  const seenGrants = new Set();
  let grantNone = false;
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
          } else if (key === "require") {
            if (requires.length >= MAX_USER_SCRIPT_REQUIRES)
              throw new Error("@require 最多 6 条");
            const normalized = requireUrl(value);
            if (requires.includes(normalized)) throw new Error("@require 不能重复");
            requires.push(normalized);
          } else if (key === "grant") {
            if (value !== "none" && !SUPPORTED_GRANTS.includes(value))
              throw new Error("不支持该 @grant；仅支持 none、GM_getValue、GM_setValue、GM_deleteValue、GM_addStyle、GM_addElement、GM_registerMenuCommand");
            if (seenGrants.has(value)) throw new Error("用户脚本元数据 @grant 不能重复");
            seenGrants.add(value);
            if (value === "none") grantNone = true;
            else grants.push(value);
          } else {
            if (Object.hasOwn(metadata, key)) throw new Error(`用户脚本元数据 @${key} 不能重复`);
            if (key === "run-at" && !RUN_AT.includes(value))
              throw new Error("@run-at 仅支持 document-start、document-end 或 document-idle");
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
  if (grantNone && grants.length)
    throw new Error("@grant none 不能与 GM_* 权限同时声明");
  if (Object.hasOwn(metadata, "noframes") && metadata.noframes !== "")
    throw new Error("@noframes 不能带值；所有用户脚本均只在顶层网页运行");
  return {
    name: metadata.name,
    version: metadata.version || "1.0",
    description: metadata.description || "",
    matches,
    excludeMatches,
    grants,
    requires,
    runAt: metadata["run-at"] || "document-end",
    source,
  };
}

function requireUrl(value) {
  if (typeof value !== "string" || !value || value.length > MAX_USER_SCRIPT_REQUIRE_URL)
    throw new Error("@require 地址为空或过长");
  const url = userScriptUrl(value);
  if (!url || url.protocol !== "https:")
    throw new Error("@require 仅支持不含凭据的公网 HTTPS 地址");
  if (url.hash) throw new Error("@require 地址不能包含片段");
  return url.href;
}

function validateUserScriptRequires(parsed, stored) {
  const urls = Array.isArray(parsed?.requires) ? parsed.requires : [];
  if (!urls.length) {
    if (stored !== undefined && stored !== null && (!Array.isArray(stored) || stored.length))
      throw new Error("用户脚本依赖数据无效");
    return [];
  }
  if (!Array.isArray(stored) || stored.length !== urls.length)
    throw new Error("用户脚本缺少依赖数据");
  let total = 0;
  return stored.map((entry, index) => {
    if (!entry || typeof entry !== "object" || Array.isArray(entry) ||
        entry.url !== urls[index] || typeof entry.source !== "string" ||
        typeof entry.sha256 !== "string" || !/^[0-9a-f]{64}$/.test(entry.sha256) ||
        !entry.source || !validUnicode(entry.source))
      throw new Error("用户脚本依赖数据无效");
    const bytes = Buffer.byteLength(entry.source, "utf8");
    if (bytes > MAX_USER_SCRIPT_REQUIRE_BYTES) throw new Error("用户脚本依赖超过 128 KiB 上限");
    if (crypto.createHash("sha256").update(entry.source, "utf8").digest("hex") !== entry.sha256)
      throw new Error("用户脚本依赖校验失败");
    total += bytes;
    if (total > MAX_USER_SCRIPT_REQUIRES_TOTAL) throw new Error("用户脚本依赖总大小超过 256 KiB 上限");
    return { url: entry.url, sha256: entry.sha256, source: entry.source };
  });
}

function combinedSource(parsed, stored) {
  const entries = validateUserScriptRequires(parsed, stored);
  if (!entries.length) return parsed.source;
  return `${entries.map((entry) => entry.source).join("\n;\n")}\n;\n${parsed.source}`;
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

function validValueKey(key) {
  return typeof key === "string" && key.length >= 1 && key.length <= MAX_USER_SCRIPT_VALUE_KEY_LENGTH;
}

function valueBytes(value) {
  const text = JSON.stringify(value);
  if (typeof text !== "string") throw new Error("值无法序列化为 JSON");
  return Buffer.byteLength(text, "utf8");
}

function normalizeValues(values) {
  if (!Array.isArray(values)) return [];
  const out = [];
  const seen = new Set();
  for (const pair of values) {
    if (out.length >= MAX_USER_SCRIPT_VALUE_KEYS) break;
    if (!Array.isArray(pair) || pair.length !== 2 || !validValueKey(pair[0]) || seen.has(pair[0])) continue;
    try {
      if (valueBytes(pair[1]) > MAX_USER_SCRIPT_VALUE_BYTES) continue;
    } catch { continue; }
    seen.add(pair[0]);
    out.push([pair[0], pair[1]]);
  }
  return out;
}

function validateUserScriptValueRecords(records) {
  if (!Array.isArray(records) || records.length > MAX_USER_SCRIPTS)
    throw new Error("用户脚本数据格式无效");
  const ids = new Set();
  const result = [];
  for (const record of records) {
    if (!record || typeof record !== "object" || Array.isArray(record) ||
        typeof record.id !== "string" || !USER_SCRIPT_ID.test(record.id) ||
        ids.has(record.id) || !Array.isArray(record.values) ||
        record.values.length > MAX_USER_SCRIPT_VALUE_KEYS)
      throw new Error("用户脚本数据记录无效");
    ids.add(record.id);
    const seen = new Set();
    const pairs = [];
    let used = 0;
    for (const pair of record.values) {
      if (!Array.isArray(pair) || pair.length !== 2 || !validValueKey(pair[0]) || seen.has(pair[0]))
        throw new Error("用户脚本数据键无效");
      seen.add(pair[0]);
      const bytes = valueBytes(pair[1]);
      if (bytes > MAX_USER_SCRIPT_VALUE_BYTES) throw new Error("用户脚本数据过大");
      used += Buffer.byteLength(pair[0], "utf8") + bytes;
      if (used > MAX_USER_SCRIPT_VALUE_BYTES) throw new Error("用户脚本数据过大");
      pairs.push([pair[0], pair[1]]);
    }
    result.push({ id: record.id, values: pairs });
  }
  return result;
}

function parsePollResult(raw) {
  if (typeof raw !== "string" || !raw || raw.length > 2 * 1024 * 1024)
    throw new Error("无效的脚本回报");
  let data;
  try { data = JSON.parse(raw); } catch { throw new Error("无效的脚本回报"); }
  if (!data || typeof data !== "object" || Array.isArray(data) || !Object.keys(data).length)
    throw new Error("无效的脚本回报");
  for (const key of Object.keys(data))
    if (!["v", "d", "c"].includes(key)) throw new Error("无效的脚本回报");
  const sets = [], deletes = [], commands = [];
  let hasCommands = false;
  if (Object.hasOwn(data, "v")) {
    if (!Array.isArray(data.v) || data.v.length > MAX_USER_SCRIPT_VALUE_KEYS)
      throw new Error("无效的脚本回报");
    for (const pair of data.v) {
      if (!Array.isArray(pair) || pair.length !== 2 || !validValueKey(pair[0]))
        throw new Error("无效的脚本回报");
      if (valueBytes(pair[1]) > MAX_USER_SCRIPT_VALUE_BYTES)
        throw new Error("无效的脚本回报");
      sets.push([pair[0], pair[1]]);
    }
  }
  if (Object.hasOwn(data, "d")) {
    if (!Array.isArray(data.d) || data.d.length > MAX_USER_SCRIPT_VALUE_KEYS)
      throw new Error("无效的脚本回报");
    for (const key of data.d) {
      if (!validValueKey(key)) throw new Error("无效的脚本回报");
      deletes.push(key);
    }
  }
  if (Object.hasOwn(data, "c")) {
    if (!Array.isArray(data.c) || data.c.length > 20)
      throw new Error("无效的脚本回报");
    hasCommands = true;
    const seen = new Set();
    for (const pair of data.c) {
      if (!Array.isArray(pair) || pair.length !== 2 || typeof pair[0] !== "string" ||
          !/^c[0-9]{1,3}$/.test(pair[0]) || seen.has(pair[0]) || typeof pair[1] !== "string")
        throw new Error("无效的脚本回报");
      const caption = pair[1].trim();
      if (!caption || caption.length > 60) throw new Error("无效的脚本回报");
      seen.add(pair[0]);
      commands.push({ id: pair[0], caption });
    }
  }
  return { sets, deletes, commands, hasCommands };
}

function applyScriptValueChanges(current, changes) {
  const next = new Map(current);
  let changed = false;
  for (const [key, value] of changes.sets) {
    const bytes = valueBytes(value);
    let used = 0;
    next.forEach((existing, name) => { used += Buffer.byteLength(name, "utf8") + valueBytes(existing); });
    if (next.has(key)) used -= Buffer.byteLength(key, "utf8") + valueBytes(next.get(key));
    else if (next.size >= MAX_USER_SCRIPT_VALUE_KEYS) continue;
    if (used + Buffer.byteLength(key, "utf8") + bytes > MAX_USER_SCRIPT_VALUE_BYTES) continue;
    if (next.has(key) && JSON.stringify(next.get(key)) === JSON.stringify(value)) continue;
    next.set(key, value);
    changed = true;
  }
  for (const key of changes.deletes) if (next.delete(key)) changed = true;
  return { changed, values: next };
}

function nonceValue(value) {
  if (value === undefined) return crypto.randomUUID();
  if (typeof value !== "string" || !RUNTIME_ID.test(value)) throw new Error("脚本运行时标识无效");
  return value;
}

function readOption(collection, key) {
  if (!collection) return undefined;
  if (typeof collection.get === "function") return collection.get(key);
  return Object.hasOwn(collection, key) ? collection[key] : undefined;
}

function parsedScript(script) {
  if (!script || typeof script !== "object" || typeof script.id !== "string" || !USER_SCRIPT_ID.test(script.id))
    throw new Error("用户脚本 ID 必须为随机 UUIDv4");
  return parseUserScript(script.source);
}

function buildUserScriptInjection(script, value, options = {}) {
  const parsed = parsedScript(script);
  const url = userScriptUrl(value);
  if (script.enabled !== true || !url || !matchesUserScript(parsed, url.href)) return "";
  const nonce = nonceValue(options.nonce);
  const entry = {
    id: script.id, nonce, source: combinedSource(parsed, script.requireData), grants: parsed.grants,
    values: normalizeValues(options.values), runAt: parsed.runAt,
  };
  // Source stays inside a JSON string until all guards pass. A malformed/hostile source cannot
  // close the runner's lexical wrapper or acquire any native/preload closure.
  return `(${RUNTIME_SOURCE})(${scriptJson({ stage: "end", url: url.href, scripts: [entry] })})`;
}

function buildDocumentStartInjection(scripts, value, options = {}) {
  const url = userScriptUrl(value);
  if (!url || !Array.isArray(scripts)) return "";
  const entries = [];
  for (const script of scripts) {
    if (!script || script.enabled !== true) continue;
    if (typeof script.id !== "string" || !USER_SCRIPT_ID.test(script.id)) continue;
    let parsed;
    try { parsed = parseUserScript(script.source); } catch { continue; }
    if (parsed.runAt !== "document-start" || !matchesUserScript(parsed, url.href)) continue;
    let source;
    try { source = combinedSource(parsed, script.requireData); } catch { continue; }
    entries.push({
      id: script.id,
      nonce: nonceValue(readOption(options.nonces, script.id)),
      source,
      grants: parsed.grants,
      values: normalizeValues(readOption(options.values, script.id)),
      runAt: parsed.runAt,
    });
    if (entries.length >= MAX_USER_SCRIPTS) break;
  }
  if (!entries.length) return "";
  return `(${RUNTIME_SOURCE})(${scriptJson({ stage: "start", url: url.href, scripts: entries })})`;
}

function buildUserScriptStartHandler(script, options = {}) {
  const parsed = parsedScript(script);
  if (script.enabled !== true || parsed.runAt !== "document-start") return "";
  const entry = {
    id: script.id,
    nonce: nonceValue(options.nonce),
    source: combinedSource(parsed, script.requireData),
    grants: parsed.grants,
    values: normalizeValues(options.values),
    patterns: [...parsed.matches],
    excludeMatches: [...parsed.excludeMatches],
    runAt: "start",
  };
  return `(${RUNTIME_SOURCE})(${scriptJson({ stage: "start", scripts: [entry] })})`;
}

function buildRuntimePoll(nonces) {
  if (!Array.isArray(nonces)) return "";
  const list = nonces.filter((nonce) => typeof nonce === "string" && RUNTIME_ID.test(nonce));
  if (!list.length) return "";
  const pairs = list.map((nonce) => [nonce, `__mica_userscript_rt_${nonce}`]);
  return `(()=>{try{const out=[];const pairs=${scriptJson(pairs)};for(let i=0;i<pairs.length;i++){const f=document[pairs[i][1]];if(typeof f==='function'){try{const r=f('poll');if(typeof r==='string'&&r)out.push([pairs[i][0],r]);}catch(e){}}}return JSON.stringify(out);}catch(e){return '[]';}})()`;
}

function buildRuntimeInvoke(nonce, commandId) {
  if (typeof nonce !== "string" || !RUNTIME_ID.test(nonce) ||
      typeof commandId !== "string" || !/^c[0-9]{1,3}$/.test(commandId))
    throw new Error("脚本命令无效");
  return `(()=>{try{const f=document[${scriptJson(`__mica_userscript_rt_${nonce}`)}];if(typeof f!=='function')return false;return f('invoke',${scriptJson(commandId)})==='1';}catch(e){return false;}})()`;
}

module.exports = {
  parseUserScript,
  matchesUserScript,
  buildUserScriptInjection,
  buildDocumentStartInjection,
  buildUserScriptStartHandler,
  buildRuntimePoll,
  buildRuntimeInvoke,
  parsePollResult,
  applyScriptValueChanges,
  validateUserScriptValueRecords,
  validateUserScriptRequires,
  combinedSource,
  requireUrl,
  userScriptUrl,
  MAX_USER_SCRIPTS,
  MAX_USER_SCRIPT_BYTES,
  MAX_USER_SCRIPT_METADATA_BYTES,
  MAX_USER_SCRIPT_STORAGE_BYTES,
  MAX_USER_SCRIPT_PATTERNS,
  MAX_USER_SCRIPT_PATTERN_LENGTH,
  MAX_USER_SCRIPT_VALUE_BYTES,
  MAX_USER_SCRIPT_VALUES_BYTES,
  MAX_USER_SCRIPT_VALUE_KEYS,
  MAX_USER_SCRIPT_VALUE_KEY_LENGTH,
  MAX_USER_SCRIPT_REQUIRES,
  MAX_USER_SCRIPT_REQUIRE_BYTES,
  MAX_USER_SCRIPT_REQUIRES_TOTAL,
  MAX_USER_SCRIPT_REQUIRE_URL,
  SUPPORTED_GRANTS,
  USER_SCRIPT_ID,
};
