export const CHROME_BOOKMARKS_BYTES = 2 * 1024 * 1024;
export const CHROME_BOOKMARKS_MAX = 2000;
const MAX_DEPTH = 12;
const CHROME_EPOCH = 11644473600000;

function validFolder(value) {
  return typeof value === "string" && value.trim() && value.trim().length <= 40 &&
    !/[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(value);
}
function cleanTitle(value, fallback) {
  if (typeof value !== "string") return fallback;
  const text = value.replace(/[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/g, " ").trim().slice(0, 160);
  return text || fallback;
}
function chromeTime(value) {
  // Chrome stores microseconds since 1601-01-01 as a decimal string, which
  // exceeds JS safe-integer range; use BigInt before converting to epoch ms.
  if (typeof value === "string" && /^\d{1,20}$/.test(value)) {
    try {
      const ms = BigInt(value) / 1000n - 11644473600000n;
      if (ms > 0n && ms <= 8640000000000000n) return Number(ms);
    } catch { /* fall through to now */ }
    return Date.now();
  }
  if (typeof value === "number" && Number.isSafeInteger(value) && value >= 0) {
    const ms = Math.floor(value / 1000) - CHROME_EPOCH;
    return ms > 0 && ms <= 8640000000000000 ? ms : Date.now();
  }
  return Date.now();
}
function canonicalUrl(raw) {
  if (typeof raw !== "string" || raw.length > 8192 || !/^https?:\/\/[^/\\\s]/i.test(raw) ||
      /[\s\\\x00-\x1f\x7f-\x9f]/.test(raw) || /^https?:\/\/[^/?#]*@/i.test(raw)) return null;
  try {
    const u = new URL(raw);
    if (!["http:", "https:"].includes(u.protocol) || u.username || u.password || !u.hostname || u.href.length > 8192)
      return null;
    const host = u.hostname.toLowerCase().replace(/\.+$/, "");
    if (!host || /(^|\.)appassets\.androidplatform\.net$/.test(host)) return null;
    return u.href;
  } catch { return null; }
}

// Read-only projection of Chrome/Edge's Bookmarks JSON. Never renders HTML or
// executes scripts; skips local/private schemes and flattens nested folders to
// the innermost non-root folder name (Mica uses single-level folders).
export function parseChromeBookmarks(raw, now = Date.now()) {
  if (typeof raw !== "string" || new TextEncoder().encode(raw).length > CHROME_BOOKMARKS_BYTES)
    throw new Error("Chrome 书签文件不存在或超过 2 MiB");
  const data = JSON.parse(raw.replace(/^\uFEFF/, ""));
  if (!data || typeof data !== "object" || data.version !== 1 || !data.roots || typeof data.roots !== "object" || Array.isArray(data.roots))
    throw new Error("请选择 Chrome 或 Edge 的 Bookmarks 书签文件");
  const records = [];
  let invalid = 0;
  const seen = new Set();
  function walk(node, folder, depth) {
    if (!node || typeof node !== "object" || depth > MAX_DEPTH || records.length + invalid > CHROME_BOOKMARKS_MAX * 2) return;
    if (node.type === "url") {
      const url = canonicalUrl(node.url);
      if (!url) { invalid++; return; }
      if (seen.has(url)) return;
      seen.add(url);
      if (records.length >= CHROME_BOOKMARKS_MAX) { invalid++; return; }
      const host = new URL(url).hostname.replace(/^www\./, "");
      records.push({
        title: cleanTitle(node.name, host),
        url,
        time: chromeTime(node.date_added ?? node.date_modified),
        ...(validFolder(folder) ? { folder: folder.trim() } : {}),
      });
      return;
    }
    if (node.type !== "folder" || !Array.isArray(node.children)) return;
    // Root display names ("Bookmarks bar", "其他书签"...) are not Mica folders.
    const own = depth === 0 ? "" : validFolder(node.name) ? node.name.trim() : folder;
    for (const child of node.children) walk(child, own, depth + 1);
  }
  for (const [key, root] of Object.entries(data.roots)) {
    if (key === "sync_transaction_version" || key === "checksum") continue;
    walk(root, "", 0);
  }
  return { records, invalid, now };
}
