const crypto = require("node:crypto");

const SESSION_SCHEMA_VERSION = 2;
const MAX_SESSION_TABS = 40;
const MAX_URL_LENGTH = 8192;
const MAX_TITLE_LENGTH = 160;
const TAB_ID = /^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$/i;
const CONTROL = /[\u0000-\u001f\u007f-\u009f]/;
const APP_ASSETS_HOST = "appassets.androidplatform.net";

// Runtime tabs may have views, accessors or toJSON methods. Persist only their
// own data fields, without evaluating those unrelated properties or getters.
function ownValue(value, key) {
  if (!value || typeof value !== "object") return undefined;
  const descriptor = Object.getOwnPropertyDescriptor(value, key);
  return descriptor && Object.hasOwn(descriptor, "value") ? descriptor.value : undefined;
}

function tabId(value) {
  return typeof value === "string" && value.length === 36 && TAB_ID.test(value)
    ? value.toLowerCase() : "";
}

function tabUrl(value, allowHome) {
  if (typeof value !== "string" || !value || value.length > MAX_URL_LENGTH || CONTROL.test(value))
    return "";
  if (allowHome && value === "mica://newtab") return value;
  try {
    // Match ordinary browsing's HTTP(S) boundary, not the user-script policy:
    // private/loopback destinations are valid browser tabs and are retained.
    const url = new URL(value);
    if (!["http:", "https:"].includes(url.protocol) || !url.hostname || url.username || url.password ||
        url.href.length > MAX_URL_LENGTH) return "";
    const host = url.hostname.toLowerCase().replace(/\.+$/, "");
    if (host === APP_ASSETS_HOST || host.endsWith(`.${APP_ASSETS_HOST}`)) return "";
    return url.href;
  } catch { return ""; }
}

function emptySession() {
  return { schemaVersion: SESSION_SCHEMA_VERSION, activeId: "", tabs: [] };
}

function parseSession(value, { maxTabs = MAX_SESSION_TABS } = {}) {
  const result = emptySession();
  const legacy = Array.isArray(value);
  if (!legacy && ownValue(value, "schemaVersion") !== SESSION_SCHEMA_VERSION) return result;
  const records = legacy ? value : ownValue(value, "tabs");
  if (!Array.isArray(records)) return result;
  // Callers may lower the cap (e.g. legacy migration), but never raise it.
  const limit = Number.isInteger(maxTabs) && maxTabs >= 0
    ? Math.min(maxTabs, MAX_SESSION_TABS) : MAX_SESSION_TABS;
  const ids = new Set();
  for (let index = 0; index < records.length && result.tabs.length < limit; index++) {
    const record = ownValue(records, index);
    if (!record || typeof record !== "object" || Array.isArray(record)) continue;
    // Never turn a private runtime tab into a normal one on disk or during migration.
    if (ownValue(record, "isPrivate") === true) continue;
    const url = tabUrl(ownValue(record, "url"), !legacy);
    const title = ownValue(record, "title");
    if (!url || typeof title !== "string") continue;
    let id = legacy ? "" : tabId(ownValue(record, "id"));
    if (legacy) {
      do { id = crypto.randomUUID(); } while (ids.has(id));
    } else if (!id || ids.has(id)) {
      // Keep the first valid occurrence: an active ID can never silently
      // select a different tab because a later record reused that ID.
      continue;
    }
    ids.add(id);
    const entry = { id, url, title: title.slice(0, MAX_TITLE_LENGTH) };
    if (!legacy && ownValue(record, "pinned") === true) entry.pinned = true;
    result.tabs.push(entry);
  }
  // Old schema-2 records have no pin flag. Stable partitioning also repairs
  // interleaved records without changing relative order within either group.
  result.tabs.sort((a, b) => Number(!!b.pinned) - Number(!!a.pinned));
  const activeId = legacy ? "" : tabId(ownValue(value, "activeId"));
  result.activeId = ids.has(activeId) ? activeId : result.tabs[0]?.id || "";
  return result;
}

function serializeSession(tabs, activeId) {
  return parseSession({ schemaVersion: SESSION_SCHEMA_VERSION, activeId, tabs });
}

module.exports = { parseSession, serializeSession, SESSION_SCHEMA_VERSION, MAX_SESSION_TABS };
