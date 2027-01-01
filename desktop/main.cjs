const {
  app,
  BrowserWindow,
  WebContentsView,
  ipcMain,
  session,
  shell,
  clipboard,
  dialog,
  nativeImage,
  safeStorage,
  nativeTheme,
  Menu,
  powerSaveBlocker,
} = require("electron");
const fs = require("node:fs");
const fsp = fs.promises;
const path = require("node:path");
const crypto = require("node:crypto");
const { NativeActionError, encodeActionError, decodeActionError } = require('../shared/action-errors.cjs');
const { parseBuildInfo, diagnosticText } = require('../shared/build-info.cjs');
const { WEBRTC_POLICY, WEBRTC_ERROR, NETWORK_BLOCKED, PROXY_PORT, BLOCKED_ROUTE,
  localProxyConfig, protectWebRTC, proxyDns, resolverOptions, lookupProxyHost, routeMatches, inspectWebRTC } = require("./network-privacy.cjs");
// Chromium's HTTP/3 transport is independent of the WebRTC ICE policy.
app.commandLine?.appendSwitch("disable-quic");
app.commandLine?.appendSwitch("dns-prefetch-disable");
// Explicit local CLI profiles are isolated before the single-instance lock.
// No renderer IPC can choose a profile or filesystem path.
const explicitProfile = typeof app.commandLine?.getSwitchValue === "function"
  ? app.commandLine.getSwitchValue("user-data-dir") : "";
if (explicitProfile) {
  if (!path.isAbsolute(explicitProfile)) throw new Error("Profile directory must be absolute");
  fs.mkdirSync(explicitProfile, { recursive: true });
  app.setPath("userData", path.resolve(explicitProfile));
}
const liveProxyTest = process.argv.includes("--live-proxy-test");
const privacyTestEnabled = process.argv.includes("--privacy-test");
const featureTestEnabled = process.argv.includes("--feature-test");
const mediaTestEnabled = process.argv.includes("--media-test");
let liveSubscription = liveProxyTest ? process.env.MICA_TEST_SUBSCRIPTION : null;
let livePassword = liveProxyTest ? process.env.MICA_TEST_SUBSCRIPTION_PASSWORD : null;
if (liveProxyTest) {
  delete process.env.MICA_TEST_SUBSCRIPTION;
  delete process.env.MICA_TEST_SUBSCRIPTION_PASSWORD;
}
if (process.argv.includes("--smoke-test") || liveProxyTest || featureTestEnabled || privacyTestEnabled || mediaTestEnabled)
  app.setPath(
    "userData",
    path.join(app.getPath("temp"), `mica-smoke-${crypto.randomUUID()}`),
  );
// Test downloads never enter the user's real Downloads directory.
if (mediaTestEnabled || liveProxyTest) {
  const downloads = path.join(app.getPath("userData"), "downloads");
  fs.mkdirSync(downloads, { recursive: true });
  app.setPath("downloads", downloads);
}
// Own the profile before any settings, partition or download state is loaded.
// Only validated HTTP(S) URLs are accepted from another process.
const ownsProfile = typeof app.requestSingleInstanceLock !== "function" || app.requestSingleInstanceLock();
let shutdownPhase = "running", shutdownPromise = null, focusWhenReady = false;
const { commandLineUrls } = require("./external-links.cjs");
let externalLinksReady = false;
const pendingExternalLinks = ownsProfile ? commandLineUrls(process.argv) : [];
if (!ownsProfile) app.quit();
function focusExistingWindow() {
  if (shutdownPhase !== "running") return;
  if (!mainWindow || mainWindow.isDestroyed()) { focusWhenReady = true; return; }
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
  focusWhenReady = false;
}
function flushExternalLinks() {
  if (!externalLinksReady || shutdownPhase !== "running" || !mainWindow || mainWindow.isDestroyed()) return;
  for (const url of pendingExternalLinks.splice(0)) requestNewTab(url, false);
}
app.on("second-instance", (_event, argv) => {
  if (!ownsProfile || shutdownPhase !== "running") return;
  pendingExternalLinks.push(...commandLineUrls(argv).slice(0, Math.max(0, 16 - pendingExternalLinks.length)));
  focusExistingWindow();
  flushExternalLinks();
});
const {
  normalizeUrl,
  searchUrl,
  searchTemplate,
  httpUrl,
  parseProfile,
  parseProfileImport,
  runtimeConfig,
  dnsServers,
  plainDnsServers,
  mihomoDns,
  parseReleaseUpdate,
  publicAddress,
  publicHostname,
  externalSchemeUrl,
  isClipboardWritePermission,
} = require("../shared/core.cjs");
const {
  parseUserScript,
  matchesUserScript,
  buildUserScriptInjection,
  buildDocumentStartInjection,
  buildRuntimePoll,
  buildRuntimeInvoke,
  parsePollResult,
  applyScriptValueChanges,
  validateUserScriptValueRecords,
  validateUserScriptRequires,
  userScriptUrl,
  MAX_USER_SCRIPTS,
  MAX_USER_SCRIPT_STORAGE_BYTES,
  MAX_USER_SCRIPT_VALUES_BYTES,
  MAX_USER_SCRIPT_VALUE_BYTES,
  MAX_USER_SCRIPT_REQUIRES,
  MAX_USER_SCRIPT_REQUIRE_BYTES,
  MAX_USER_SCRIPT_REQUIRES_TOTAL,
  USER_SCRIPT_ID,
} = require("../shared/userscripts.cjs");
const { DownloadManager } = require("./downloads.cjs");
const { compileAdBlock, domain } = require("../shared/adblock.cjs");
const library = require("./library.cjs");
const { dueForAutoSleep, allowList: autoSleepAllowList, AUTO_SLEEP_MINUTES } = require("../shared/auto-sleep.cjs");
const { selectionQuery, selectionSearchUrl } = require("../shared/selection.cjs");
const browserHistory = require("../shared/history.cjs");
const credentialStoreLib = require("../shared/credentials.cjs");
const { CredentialCsvImport } = require('./credential-csv.cjs');
const credentialCsvImport = new CredentialCsvImport();
const backupFormat = require("../shared/backup.cjs");
const backupIO = require("./backup.cjs");
const { commitFiles } = require("./fs-txn.cjs");
const { Worker } = require("node:worker_threads");
const { VaultStore } = require("./vault.cjs");
const credentialForm = fs.readFileSync(path.join(__dirname, "../shared/credential-form.js"), "utf8");
const credentialRequests = new WeakSet();
const { CredentialSubmissions } = require('./credential-submissions.cjs');
const credentialSubmissions = new CredentialSubmissions();
const credentialMonitor = fs.readFileSync(path.join(__dirname, '../shared/credential-monitor.js'), 'utf8');
const { SiteZoom, PageFind, currentPage } = require("./page-tools.cjs");
const { contextMenuTemplate, MAX_COPY } = require("./context-menu.cjs");
const { showPageSource } = require("./page-source.cjs");
const pageFind = new PageFind(send);
let normalZoom = new SiteZoom();
const zoomFor = tab => tab?.isPrivate ? privateGroup?.zoom : normalZoom;
// This stack never participates in snapshots or session persistence.
let closedTabs = [];
let adFilter = compileAdBlock();
const { parseSession, serializeSession, MAX_SESSION_TABS } = require("../shared/session.cjs");
const isDev = !app.isPackaged && process.argv.includes("--dev");
const isAndroid = process.platform === "android";
const PORT = Number(process.env.MICA_DEV_PORT || 5173);
let mainWindow = null,
  downloadManager = null,
  partition = null,
  windowViews = new Map(),
  state = {
    tabs: [],
    activeId: "",
    bookmarks: [],
    bookmarkRevision: 0,
    history: [],
    historyRevision: 0,
    searchQueries: [],
    searchQueryRevision: 0,
    credentials: [],
    credentialRevision: 0,
    credentialsLocked: false,
    downloads: [],
    profiles: [],
    proxy: { enabled: false, status: "未连接", coreAvailable: false },
    settings: {
      theme: "system",
      connections: 8,
      searchEngine: "bing",
      searchTemplate: "",
      downloadLimit: 0,
      restoreSession: true,
      bookmarkBar: true,
      developerMode: false,
      webDebugging: false,
    },
  };
const WEB_PARTITION = "persist:mica-browser-v1";
const DEFAULT_SETTINGS = {
  theme: "system",
  connections: 8,
  searchEngine: "bing",
  searchTemplate: "",
  downloadLimit: 0,
  dns: "",
  proxyKillSwitch: true,
  proxyDnsProtection: true,
  restoreSession: true,
  developerMode: false,
  webDebugging: false,
  autoSleep: false,
  autoSleepMinutes: 30,
  sleepAllow: [],
  credentialHints: true,
  bookmarkBar: true,
};
const { limits: DOWNLOAD_LIMITS } = require("./rate.cjs");
// Code is kept separately from the public state/snapshot and from browser settings.
let userScripts = [];
let userScriptStorageBlocked = false;
let userScriptInstallBusy = false;
let userScriptValues = new Map();
let userScriptValuesBlocked = false;
let userScriptValuesWarned = false;
const userScriptNonces = new Map();
const userScriptCommands = new Map();
const userScriptPolling = new Set();
let lastBackgroundUserScriptPoll = 0;
const {videoControl,sleepTab} = require('./playback.cjs');
const { SiteControls } = require('./sites.cjs');
const { PageFullscreen } = require('./fullscreen.cjs');
const { readArticle, requestIcon, pickWallpaper } = require('./comfort.cjs');
const { Translations, request: requestTranslation, options: translationOptions } = require('./translation.cjs');
const { TranslationSettings } = require('./translation-settings.cjs');
let translationSettings;
const translations = new Translations((text, target, signal, service) => {
  if (!partition || networkBlocked()) throw new Error(NETWORK_BLOCKED);
  return requestTranslation(partition, text, target, signal, service);
});
const pageFullscreen = new PageFullscreen({ activeTab, getWindow: () => mainWindow,
  running: () => shutdownPhase === 'running', changed: positionViews });
const sites = new SiteControls({ activeTab, getWindow: () => mainWindow, dialog, changed: emitSnapshot, getRevision: () => viewportRevision,
  fullscreen: (wc, details, origin) => pageFullscreen.permit(wc, details, origin, partition) });
let coreProcess = null,
  coreController = null,
  coreSecret = null;
let coreCfgFile = null;
let proxyPort = PROXY_PORT;
let lastTelemetry = Date.now();
let historiesByUrl = new Map();
let historyWriteTimer = null;
let passwordVault = null;
let viewportRevision = 0;
const PRIVATE_CLEANUP_TIMEOUT_MS = 5000;
const privateCleanupTasks = new Set();
const clamp = (v, min, max) => Math.max(min, Math.min(max, Number(v) || min));
function send(data) {
  if (mainWindow && !mainWindow.isDestroyed())
    mainWindow.webContents.send("mica:event", data);
}
function notify(message, global = false) {
  send({ type: "toast", message: String(message).slice(0, 500), global });
}
let externalPromptOpen = false;
async function requestExternalOpen(url, tab) {
  const safe = externalSchemeUrl(url);
  if (!safe) return;
  if (externalPromptOpen) { notify("请先处理当前的外部应用确认提示"); return; }
  externalPromptOpen = true;
  const scheme = safe.split(":")[0].toLowerCase() + ":";
  const detailUrl = safe.length > 320 ? safe.slice(0, 320) + "…" : safe;
  const source = (() => { try { return new URL(tab?.url || "").host || "浏览器页面"; } catch { return "浏览器页面"; } })();
  const options = {
    type: "question",
    buttons: ["打开外部应用", "取消"],
    defaultId: 1,
    cancelId: 1,
    noLink: true,
    title: "打开外部应用？",
    message: `是否允许打开 ${scheme} 协议对应的程序？`,
    detail: `来源：${source}\n地址：${detailUrl}\n\n外部程序可能读取地址中的参数，请仅在你信任来源页面时继续。`,
  };
  try {
    const result = mainWindow && !mainWindow.isDestroyed()
      ? await dialog.showMessageBox(mainWindow, options)
      : await dialog.showMessageBox(options);
    if (result?.response === 0) await shell.openExternal(safe);
  } catch {
    notify("未能打开外部应用，请确认已安装对应程序");
  } finally {
    externalPromptOpen = false;
  }
}
let buildIdentity;
function softwareVersion() { return app.getVersion() + (isDev ? '-dev' : ''); }
function buildInfo() {
  if (isDev) return null; // Vite serves live sources, not the identity of an older dist directory.
  if (buildIdentity === undefined) buildIdentity = loadJson(path.join(__dirname, '../dist/build-info.json'), null,
    value => parseBuildInfo(value, app.getVersion()));
  return buildIdentity;
}
function runtimeInfo() {
  return { applicationId: 'cn.czzu.mica', engine: 'Chromium', engineVersion: process.versions.chrome || 'unknown',
    electron: process.versions.electron || 'unknown' };
}
let credentialSummary = { revision: -1, locked: false, rows: [] };
let sentBookmarkRevision = -1, sentHistoryRevision = -1, sentSearchQueryRevision = -1;
let sentCredentialRevision = -1, sentCredentialLocked;
function resetSnapshotDeltas() {
  sentBookmarkRevision = sentHistoryRevision = sentSearchQueryRevision = sentCredentialRevision = -1;
  sentCredentialLocked = undefined;
}
function snapshot(full = true) {
  const { bookmarks, history, searchQueries, credentials, ...metadata } = state;
  if (credentialSummary.revision !== state.credentialRevision || credentialSummary.locked !== state.credentialsLocked)
    credentialSummary = { revision: state.credentialRevision, locked: state.credentialsLocked,
      rows: state.credentialsLocked ? [] : credentialStoreLib.publicList(credentials) };
  const result = {
    platform: "windows",
    version: softwareVersion(),
    build: buildInfo(),
    runtime: runtimeInfo(),
    downloadCapabilities: { maxItems: 100, maxBatch: 100, commands: ['pause', 'resume', 'retry', 'removeCompleted'] },
    viewportRevision,
    ...metadata,
    proxy: { ...state.proxy, webRtcPolicy: WEBRTC_POLICY, secureDns: strictResolver,
      killSwitch: state.settings.proxyKillSwitch !== false, dnsProtection: state.settings.proxyDnsProtection !== false },
    privateAvailable: true,
    canReopen: !!closedTabs.length && state.tabs.length < MAX_SESSION_TABS && !activeTab()?.isPrivate,
    adBlock: { ...adFilter.settings, builtIn: adFilter.builtIn },
    scripts: userScripts.map(userScriptSummary),
    profiles: state.profiles.map((p) => ({
      id: p.id,
      name: p.name,
      count: p.nodes.length,
      updated: p.updated,
      nodes: p.nodes.map((n) => n.name),
      selected: p.selected,
      excludedUnsafeTls: p.excludedUnsafeTls || 0,
    })),
    downloads: downloadManager ? downloadManager.snapshot() : [],
    siteClearAvailable: true,
    tabs: state.tabs.map(({ view, lastActiveAt, ...tab }, index) => ({
      ...tab,
      mediaPermission: tab.id === state.activeId ? sites.status(state.tabs[index]) : 'denied',
      sleeping: !!tab.restored && !tab.isPrivate,
      pinned: !!tab.pinned,
      audible: !tab.isPrivate && !!view?.webContents?.isCurrentlyAudible?.(),
      muted: !tab.isPrivate && !!view?.webContents?.isAudioMuted?.(),
      documentRevision: tab.documentRevision ?? 0,
      zoom: zoomFor(tab)?.get(tab.url) ?? 100,
      loading: tab.loading || false,
      canGoBack: view?.webContents?.navigationHistory?.canGoBack() || false,
      canGoForward:
        view?.webContents?.navigationHistory?.canGoForward() || false,
      scriptCommands: userScriptCommands.get(tab.id) || [],
    })),
  };
  if (full || sentBookmarkRevision !== state.bookmarkRevision) result.bookmarks = bookmarks.slice(0, 2000);
  if (full || sentHistoryRevision !== state.historyRevision) result.history = history.slice(0, browserHistory.MAX_HISTORY);
  if (full || sentSearchQueryRevision !== state.searchQueryRevision) result.searchQueries = searchQueries.slice(0, browserHistory.MAX_SEARCH_QUERIES);
  if (full || sentCredentialRevision !== state.credentialRevision || sentCredentialLocked !== state.credentialsLocked) result.credentials = credentialSummary.rows;
  // A queried snapshot can arrive after a push. Only pushes establish the delta baseline.
  if (!full) {
    sentBookmarkRevision = state.bookmarkRevision; sentHistoryRevision = state.historyRevision;
    sentSearchQueryRevision = state.searchQueryRevision;
    sentCredentialRevision = state.credentialRevision; sentCredentialLocked = state.credentialsLocked;
  }
  return result;
}
function emitSnapshot() {
  if (!mainWindow || mainWindow.isDestroyed() || mainWindow.webContents.isDestroyed()) return;
  send({ type: "snapshot", data: snapshot(false) });
}
function dataPath(...p) {
  return path.join(app.getPath("userData"), ...p);
}
function atomicJson(file, data, space = 2) {
  fs.mkdirSync(path.dirname(file), { recursive: true });
  const temp = `${file}.${process.pid}.tmp`;
  fs.writeFileSync(temp, JSON.stringify(data, null, space), { mode: 0o600 });
  fs.renameSync(temp, file);
}
function loadJson(file, fallback, validate = (v) => v) {
  try {
    return validate(JSON.parse(fs.readFileSync(file, "utf8")));
  } catch {
    return fallback;
  }
}
function userScriptMetadata(script) {
  return {
    name: script.name,
    version: script.version,
    description: script.description,
    matches: [...script.matches],
    excludeMatches: [...script.excludeMatches],
    grants: [...(script.grants || [])],
    requires: [...(script.requires || [])],
    runAt: script.runAt || "document-end",
  };
}
function userScriptSummary(script) {
  return { id: script.id, ...userScriptMetadata(script), enabled: script.enabled };
}
function validateUserScriptRecords(records) {
  if (!Array.isArray(records) || records.length > MAX_USER_SCRIPTS)
    throw new Error("用户脚本存储格式或数量无效");
  const ids = new Set();
  return records.map((record) => {
    if (!record || typeof record !== "object" || Array.isArray(record) ||
        typeof record.id !== "string" || !USER_SCRIPT_ID.test(record.id) ||
        ids.has(record.id) || typeof record.enabled !== "boolean")
      throw new Error("用户脚本存储记录无效或 ID 重复");
    ids.add(record.id);
    const parsed = parseUserScript(record.source);
    const requireData = validateUserScriptRequires(parsed, record.requireData ?? record.requires);
    return { id: record.id, enabled: record.enabled, ...parsed, ...(requireData.length ? { requireData } : {}) };
  });
}
function loadUserScripts() {
  let fd;
  try {
    fd = fs.openSync(dataPath("userscripts.json"), "r");
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.size > MAX_USER_SCRIPT_STORAGE_BYTES)
      throw new Error("用户脚本存储超过大小限制");
    // A fixed-size read also bounds memory if the file grows between stat and read.
    const bytes = Buffer.alloc(MAX_USER_SCRIPT_STORAGE_BYTES + 1);
    let size = 0;
    while (size < bytes.length) {
      const count = fs.readSync(fd, bytes, size, bytes.length - size, null);
      if (!count) break;
      size += count;
    }
    if (size > MAX_USER_SCRIPT_STORAGE_BYTES) throw new Error("用户脚本存储超过大小限制");
    const text = new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(0, size));
    userScripts = validateUserScriptRecords(JSON.parse(text));
    userScriptStorageBlocked = false;
  } catch (error) {
    userScripts = [];
    userScriptStorageBlocked = error.code !== "ENOENT";
    // Do not reveal source, matched URLs, or corrupt file contents in logs.
    if (userScriptStorageBlocked) console.warn("User script storage was not loaded; original file preserved.");
  } finally {
    if (fd !== undefined) fs.closeSync(fd);
  }
}
function scriptRecord({ id, enabled, source, requireData }) {
  return { id, enabled, source, ...(requireData?.length ? { requires: requireData } : {}) };
}
function prepareUserScripts(next) {
  if (userScriptStorageBlocked)
    throw new Error("用户脚本存储损坏或超限，已保留原文件；请先备份并修复 userscripts.json");
  const validated = validateUserScriptRecords(next);
  const records = validated.map(scriptRecord);
  const text = JSON.stringify(records);
  if (Buffer.byteLength(text, "utf8") > MAX_USER_SCRIPT_STORAGE_BYTES)
    throw new Error("用户脚本存储超过 16 MiB 限制");
  return { validated, text };
}
function saveUserScripts(next) {
  const { validated, text } = prepareUserScripts(next);
  atomicJson(dataPath("userscripts.json"), JSON.parse(text), 0);
  userScripts = validated;
}
function userScriptById(id) {
  if (typeof id !== "string" || !USER_SCRIPT_ID.test(id)) throw new Error("用户脚本 ID 无效");
  const script = userScripts.find((item) => item.id === id);
  if (!script) throw new Error("用户脚本不存在");
  return script;
}
function loadUserScriptValues() {
  let fd;
  try {
    fd = fs.openSync(dataPath("userscript-values.json"), "r");
    const stat = fs.fstatSync(fd);
    if (!stat.isFile() || stat.size > MAX_USER_SCRIPT_VALUES_BYTES)
      throw new Error("用户脚本数据超过大小限制");
    const bytes = Buffer.alloc(MAX_USER_SCRIPT_VALUES_BYTES + 1);
    let size = 0;
    while (size < bytes.length) {
      const count = fs.readSync(fd, bytes, size, bytes.length - size, null);
      if (!count) break;
      size += count;
    }
    if (size > MAX_USER_SCRIPT_VALUES_BYTES) throw new Error("用户脚本数据超过大小限制");
    const text = new TextDecoder("utf-8", { fatal: true }).decode(bytes.subarray(0, size));
    const records = validateUserScriptValueRecords(JSON.parse(text));
    userScriptValues = new Map(records.map((record) => [record.id, new Map(record.values)]));
    userScriptValuesBlocked = false;
  } catch (error) {
    userScriptValues = new Map();
    userScriptValuesBlocked = error.code !== "ENOENT";
    if (userScriptValuesBlocked) console.warn("User script data was not loaded; original file preserved.");
  } finally {
    if (fd !== undefined) fs.closeSync(fd);
  }
}
function saveUserScriptValues(next = userScriptValues) {
  if (userScriptValuesBlocked)
    throw new Error("用户脚本数据文件损坏或超限，已暂停保存；请先备份并修复 userscript-values.json");
  const records = [];
  for (const [id, values] of next) {
    if (!values.size) continue;
    records.push({ id, values: [...values.entries()] });
  }
  const text = JSON.stringify(records);
  if (Buffer.byteLength(text, "utf8") > MAX_USER_SCRIPT_VALUES_BYTES)
    throw new Error("用户脚本数据超过 8 MiB 总上限");
  validateUserScriptValueRecords(records);
  atomicJson(dataPath("userscript-values.json"), records, 0);
}
function valuesForScript(scriptId) {
  const values = userScriptValues.get(scriptId);
  return values ? [...values.entries()] : [];
}
function tabUserScriptNonces(tab) {
  let nonces = userScriptNonces.get(tab.id);
  if (!nonces) { nonces = new Map(); userScriptNonces.set(tab.id, nonces); }
  return nonces;
}
function userScriptNonce(tab, scriptId) {
  const nonces = tabUserScriptNonces(tab);
  let nonce = nonces.get(scriptId);
  if (!nonce) { nonce = crypto.randomUUID(); nonces.set(scriptId, nonce); }
  return nonce;
}
function forgetUserScriptRuntime(scriptId) {
  let changed = false;
  for (const [tabId, nonces] of userScriptNonces) if (nonces.delete(scriptId)) changed = true;
  for (const [tabId, commands] of userScriptCommands) {
    const kept = commands.filter((command) => !command.id.startsWith(`${scriptId}:`));
    if (kept.length !== commands.length) {
      changed = true;
      if (kept.length) userScriptCommands.set(tabId, kept);
      else userScriptCommands.delete(tabId);
    }
  }
  if (changed) publishSnapshotSoon();
}
function warnUserScriptValuesOnce() {
  if (userScriptValuesWarned) return;
  userScriptValuesWarned = true;
  notify("用户脚本数据未能保存；请检查本地存储文件或 8 MiB 上限。");
}
async function fetchUserScriptRequire(url) {
  if (!partition) throw new Error("网络尚未就绪，请稍后重试");
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 20000);
  try {
    const response = await partition.fetch(url, {
      redirect: "follow",
      signal: controller.signal,
      headers: { Accept: "application/javascript, text/javascript, text/plain, */*" },
    });
    if (!response.ok) throw new Error(`依赖下载失败（HTTP ${response.status}）：${url}`);
    const finalUrl = userScriptUrl(response.url || url);
    if (!finalUrl || finalUrl.protocol !== "https:")
      throw new Error(`依赖被重定向到不安全或本地地址：${url}`);
    const type = (response.headers.get("content-type") || "").toLowerCase();
    if (type.startsWith("text/html")) throw new Error(`依赖地址返回了网页而非脚本：${url}`);
    const declared = Number(response.headers.get("content-length") || 0);
    if (declared > MAX_USER_SCRIPT_REQUIRE_BYTES) throw new Error(`依赖脚本超过 128 KiB 上限：${url}`);
    if (!response.body) throw new Error(`依赖响应为空：${url}`);
    const reader = response.body.getReader();
    const chunks = [];
    let size = 0;
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      size += value.byteLength;
      if (size > MAX_USER_SCRIPT_REQUIRE_BYTES) {
        try { await reader.cancel(); } catch {}
        throw new Error(`依赖脚本超过 128 KiB 上限：${url}`);
      }
      chunks.push(Buffer.from(value));
    }
    const bytes = Buffer.concat(chunks, size);
    if (!bytes.length) throw new Error(`依赖脚本为空：${url}`);
    let text;
    try { text = new TextDecoder("utf-8", { fatal: true }).decode(bytes); }
    catch { throw new Error(`依赖脚本不是有效的 UTF-8 文本：${url}`); }
    if (text.charCodeAt(0) === 0xfeff) text = text.slice(1);
    if (!text.trim()) throw new Error(`依赖脚本为空：${url}`);
    return { url, sha256: crypto.createHash("sha256").update(text, "utf8").digest("hex"), source: text };
  } catch (error) {
    if (error?.name === "AbortError" || error?.name === "TimeoutError") throw new Error(`依赖下载超时：${url}`);
    if (error instanceof Error && /^[\u4e00-\u9fff]/.test(error.message)) throw error;
    throw new Error(`依赖下载失败，请检查网络或代理设置：${url}`);
  } finally {
    clearTimeout(timer);
  }
}
async function fetchUserScriptRequires(urls) {
  const result = [];
  let total = 0;
  for (const url of urls) {
    const entry = await fetchUserScriptRequire(url);
    total += Buffer.byteLength(entry.source, "utf8");
    if (total > MAX_USER_SCRIPT_REQUIRES_TOTAL) throw new Error("依赖脚本总大小超过 256 KiB 上限");
    result.push(entry);
  }
  return result;
}
async function installUserScript(source) {
  const parsed = parseUserScript(source);
  if (userScriptStorageBlocked) throw new Error("用户脚本存储未通过校验，请先修复原文件");
  if (userScripts.length >= MAX_USER_SCRIPTS) throw new Error("用户脚本最多安装 50 个，请先移除一些脚本");
  if (userScriptInstallBusy) throw new Error("请先完成当前脚本安装");
  userScriptInstallBusy = true;
  try {
    const { response } = await dialog.showMessageBox(mainWindow, {
      type: "warning",
      title: "安装用户脚本",
      message: `是否安装用户脚本“${parsed.name}”？`,
      detail: [
        "此脚本可以读取、修改和发送匹配网站的数据，并非与网站隔离的沙箱；只应安装您已审阅且信任的代码。",
        "它使用网站主世界的普通网页权限，不提供 Node、预加载或原生 API；这不是 Chrome 扩展。",
        parsed.grants.length
          ? `声明的 GM 能力：${parsed.grants.join("、")}（仅限这些接口；数据只保存在本机，每脚本最多 256 KiB）。`
          : "未声明 GM 能力（@grant none 或省略）。",
        `执行时机：@run-at ${parsed.runAt}${parsed.runAt === "document-start" ? "（尽早执行；Android 取决于系统 WebView 支持）" : ""}。所有脚本仅在顶层 HTTP／HTTPS 网页运行；仅做主机语法及字面 IP 检查，不保证域名解析为公网地址。`,
        ...(parsed.requires.length ? [
          "",
          "确认后将立即下载并保存以下依赖脚本（仅 HTTPS 公网地址，最多 6 个，单个 128 KiB、总计 256 KiB；之后运行不再联网下载）：",
          ...parsed.requires,
        ] : []),
        "启用、关闭或移除后都需要重新加载网页；不能撤销当前页面中已执行的 JavaScript。",
        "",
        "匹配网站／路径：", ...parsed.matches,
        ...(parsed.excludeMatches.length ? ["", "排除网站／路径：", ...parsed.excludeMatches] : []),
      ].join("\n"),
      buttons: ["取消", "安装（默认关闭）"],
      defaultId: 0,
      cancelId: 0,
      noLink: true,
    });
    if (response !== 1) return null;
    const requireData = parsed.requires.length ? await fetchUserScriptRequires(parsed.requires) : [];
    // Another confirmation may have completed while this native dialog or dependency download was active.
    if (userScripts.length >= MAX_USER_SCRIPTS) throw new Error("用户脚本数量已达 50 个上限");
    const script = { id: crypto.randomUUID(), enabled: false, ...parsed, ...(requireData.length ? { requireData } : {}) };
    saveUserScripts([...userScripts, script]);
    emitSnapshot();
    notify("用户脚本已安装，默认关闭；启用后请重新加载网页。");
    return userScriptSummary(script);
  } finally {
    userScriptInstallBusy = false;
  }
}
async function injectUserScripts(tab) {
  if (tab.isPrivate) return;
  const wc = tab.view?.webContents;
  if (!wc || wc.isDestroyed() || tab.url === "mica://newtab" || tab.error || wc.isLoadingMainFrame()) return;
  const expectedUrl = wc.getURL();
  const frame = wc.mainFrame;
  for (const script of [...userScripts]) {
    if (script.enabled !== true || !matchesUserScript(script, expectedUrl)) continue;
    if (wc.isDestroyed() || wc.isLoadingMainFrame() || wc.getURL() !== expectedUrl ||
        wc.mainFrame !== frame || tab.url === "mica://newtab" || tab.error) return;
    // Changes take effect on the next document, never by executing in response to a UI toggle.
    if (!userScripts.some((item) => item.id === script.id && item.enabled)) continue;
    try {
      const code = buildUserScriptInjection(script, expectedUrl, {
        nonce: userScriptNonce(tab, script.id),
        values: valuesForScript(script.id),
      });
      if (!code) continue;
      const result = await frame.executeJavaScript(code, false);
      if (result === "failed") notify("有用户脚本未能执行；请检查脚本兼容性后重新加载网页。");
    } catch {
      if (!wc.isDestroyed() && wc.getURL() === expectedUrl && !wc.isLoadingMainFrame())
        notify("有用户脚本未能执行；请检查脚本兼容性后重新加载网页。");
    }
  }
  void flushUserScriptTab(tab);
}
async function flushUserScriptTab(tab) {
  if (!tab || tab.isPrivate || !state.tabs.includes(tab) || shutdownPhase === "complete" || userScriptPolling.has(tab.id)) return;
  const wc = tab.view?.webContents;
  if (!wc || wc.isDestroyed() || tab.url === "mica://newtab" || tab.error || wc.isLoadingMainFrame()) return;
  const nonces = userScriptNonces.get(tab.id);
  if (!nonces || !nonces.size) return;
  const code = buildRuntimePoll([...nonces.values()]);
  if (!code) return;
  const url = wc.getURL();
  const revision = tab.documentRevision ?? 0;
  userScriptPolling.add(tab.id);
  try {
    const raw = await wc.mainFrame.executeJavaScript(code, false);
    if (typeof raw !== "string" || !raw || raw.length > 2 * 1024 * 1024) return;
    if (!state.tabs.includes(tab) || tab.view?.webContents !== wc || wc.isDestroyed() ||
        wc.getURL() !== url || wc.isLoadingMainFrame() || (tab.documentRevision ?? 0) !== revision) return;
    let list;
    try { list = JSON.parse(raw); } catch { return; }
    if (!Array.isArray(list) || list.length > nonces.size) return;
    const reverse = new Map([...nonces.entries()].map(([scriptId, nonce]) => [nonce, scriptId]));
    const candidate = new Map(userScriptValues);
    let valuesChanged = false;
    const commandUpdates = new Map();
    for (const item of list) {
      if (!Array.isArray(item) || item.length !== 2) continue;
      const [nonce, payload] = item;
      const scriptId = reverse.get(nonce);
      if (!scriptId || typeof payload !== "string") continue;
      const script = userScripts.find((entry) => entry.id === scriptId && entry.enabled);
      if (!script) continue;
      let parsed;
      try { parsed = parsePollResult(payload); } catch { continue; }
      if (parsed.sets.length || parsed.deletes.length) {
        const current = candidate.get(scriptId) || new Map();
        const applied = applyScriptValueChanges(current, parsed);
        if (applied.changed) { candidate.set(scriptId, applied.values); valuesChanged = true; }
      }
      if (parsed.hasCommands) commandUpdates.set(scriptId, parsed.commands);
    }
    if (valuesChanged) {
      if (userScriptValuesBlocked) warnUserScriptValuesOnce();
      else {
        try { saveUserScriptValues(candidate); userScriptValues = candidate; }
        catch { warnUserScriptValuesOnce(); }
      }
    }
    if (commandUpdates.size) {
      const previous = userScriptCommands.get(tab.id) || [];
      const next = [];
      for (const script of userScripts) {
        if (!script.enabled) continue;
        const commands = commandUpdates.has(script.id)
          ? commandUpdates.get(script.id)
          : previous
              .filter((command) => command.id.startsWith(`${script.id}:`))
              .map((command) => ({ id: command.id.slice(script.id.length + 1), caption: command.caption }));
        for (const command of commands) next.push({ id: `${script.id}:${command.id}`, caption: command.caption });
      }
      if (JSON.stringify(previous) !== JSON.stringify(next)) {
        if (next.length) userScriptCommands.set(tab.id, next);
        else userScriptCommands.delete(tab.id);
        if (tab.id === state.activeId) publishSnapshotSoon();
      }
    }
  } catch {
    // A navigating or closing page can reject evaluation; the next poll or load retries.
  } finally {
    userScriptPolling.delete(tab.id);
  }
}
function startUserScriptPolling() {
  const timer = setInterval(() => {
    if (shutdownPhase !== "running" || !userScripts.some((script) => script.enabled)) return;
    const current = activeTab();
    if (current && !current.isPrivate) void flushUserScriptTab(current);
    const now = Date.now();
    if (now - lastBackgroundUserScriptPoll >= 15000) {
      lastBackgroundUserScriptPoll = now;
      for (const tab of state.tabs) if (tab !== current && !tab.isPrivate) void flushUserScriptTab(tab);
    }
  }, 1500);
  if (typeof timer.unref === "function") timer.unref();
}
async function flushAllUserScripts() {
  const tabs = state.tabs.filter((tab) => !tab.isPrivate && tab.view && !tab.restored);
  await Promise.allSettled(tabs.map((tab) => flushUserScriptTab(tab)));
}
function validExternal(value, { httpsOnly = false } = {}) {
  try {
    const u = new URL(value);
    return (
      (httpsOnly
        ? u.protocol === "https:"
        : ["https:", "http:"].includes(u.protocol)) &&
      !u.username &&
      !u.password &&
      u.hostname
    );
  } catch {
    return false;
  }
}
function validTabUrl(value) {
  try {
    const u = new URL(value);
    return (
      ["http:", "https:"].includes(u.protocol) &&
      u.hostname &&
      !u.username &&
      !u.password
    );
  } catch {
    return false;
  }
}
function scheduleHistory() {
  clearTimeout(historyWriteTimer);
  historyWriteTimer = setTimeout(
    () => atomicJson(dataPath("history.json"), state.history),
    450,
  );
}
function recordSearchQueries(input, isPrivate) {
  if (isPrivate) return null;
  const result = browserHistory.recordQuery(state.searchQueries, input);
  if (!result || !result.changed) return null;
  state.searchQueries = result.rows;
  state.searchQueryRevision++;
  atomicJson(dataPath("search-queries.json"), state.searchQueries);
  return result.rows[0]?.text ?? null;
}
function replaceSearchQueries(next) {
  atomicJson(dataPath("search-queries.json"), next);
  state.searchQueries = next;
  state.searchQueryRevision++;
  emitSnapshot();
}
function persistCredentials(next) {
  if (!passwordVault) passwordVault = new VaultStore({ safeStorage, file: dataPath("passwords.enc") });
  if (state.credentialsLocked)
    throw new NativeActionError('VAULT_LOCKED', "密码本已锁定或文件无法解密，未修改任何记录");
  return passwordVault.save(next);
}
function saveBrowserState(bookmarks = state.bookmarks) {
  atomicJson(dataPath("browser.json"), { bookmarks, settings: state.settings });
}
function replaceBookmarks(next) {
  saveBrowserState(next);
  state.bookmarks = next;
  state.bookmarkRevision++;
  emitSnapshot();
}
function replaceHistory(next, clear = false) {
  atomicJson(dataPath("history.json"), next);
  clearTimeout(historyWriteTimer);
  if (clear) closedTabs = [];
  else {
    const kept = new Set(next.map(row => row.url));
    const removed = new Set(state.history.filter(row => !kept.has(row.url)).map(row => row.url));
    closedTabs = closedTabs.filter(entry => !removed.has(entry.url));
  }
  state.history = next;
  state.historyRevision++;
  emitSnapshot();
}
function pickHeaderFilename(header, fallback) {
  const m =
    /filename\*=UTF-8''([^;]+)/i.exec(header || "") ||
    /filename="?([^";]+)"?/i.exec(header || "");
  try {
    return path.basename(
      decodeURIComponent(m ? m[1] : fallback).replaceAll("\\", "/"),
    );
  } catch {
    return path.basename(fallback);
  }
}
async function readBodyLimited(response, limit, timeout = 15000) {
  const reader = response.body?.getReader();
  if (!reader) throw new Error("服务器未返回内容");
  const chunks = [];
  let total = 0;
  const timer = setTimeout(() => reader.cancel().catch(() => {}), timeout);
  try {
    while (true) {
      const { done, value } = await reader.read();
      if (done) break;
      total += value.byteLength;
      if (total > limit) {
        await reader.cancel();
        throw new Error(`订阅超过 ${Math.round(limit / 1024 / 1024)} MB`);
      }
      chunks.push(Buffer.from(value));
    }
  } finally {
    clearTimeout(timer);
    reader.releaseLock?.();
  }
  return Buffer.concat(chunks);
}
let dnsResolver = null, dnsCore = null, dnsCorePort = 0, dnsCoreController = 0, dnsCoreSecret = "", dnsCoreCfg = "";
let activeProxyProfile = null, activeProxyNode = "";
let strictResolver = false;
const subscriptionRequests = new Set();
async function publicLookup(host, secure = false) {
  host = host.replace(/^\[|\]$/g, "");
  if (!publicHostname(host))
    throw new Error("订阅或节点地址不能指向本机或私有网络");
  let addresses;
  const nodeNet = require("node:net");
  if (nodeNet.isIP(host)) {
    addresses = [{ address: host, family: nodeNet.isIP(host) }];
  } else if (secure) {
    addresses = await lookupProxyHost(partition, host);
  } else if (dnsResolver) {
    const [v4, v6] = await Promise.all([
      dnsResolver.resolve4(host).catch(() => []),
      dnsResolver.resolve6(host).catch(() => []),
    ]);
    addresses = [
      ...v4.map((address) => ({ address, family: 4 })),
      ...v6.map((address) => ({ address, family: 6 })),
    ];
  } else {
    addresses = await require("node:dns").promises.lookup(host, { all: true });
  }
  if (
    !addresses.length ||
    addresses.some((item) => !publicAddress(item.address))
  )
    throw new Error("订阅或节点解析到私有或保留网络");
  return addresses[0];
}
async function publicSubscriptionFetch(raw, headers, timeout, maxBytes) {
  // This pinned HTTPS client is not a Chromium session: never let it silently
  // bypass the protected route. Pasted subscriptions still work offline.
  function checkRoute() {
    if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
    if (state.proxy.enabled && (state.settings.proxyKillSwitch || strictResolver))
      throw new NativeActionError('NETWORK_BLOCKED', "代理保护期间不可直连订阅地址，请粘贴订阅内容或先断开代理");
  }
  checkRoute();
  const url = new URL(httpUrl(raw, true));
  const pinned = await publicLookup(url.hostname);
  checkRoute();
  return new Promise((resolve, reject) => {
    const request = require("node:https").get(
      url,
      {
        headers,
        timeout,
        lookup: (_host, options, callback) =>
          options.all
            ? callback(null, [pinned])
            : callback(null, pinned.address, pinned.family),
      },
      (res) => {
        // Keep ciphertext as bytes. A Response constructed with even a zero-byte
        // body throws on 204, 205 and 304 outside the original Promise executor.
        res.once("error", () => reject(new Error("订阅响应读取失败")));
        if ([301, 302, 303, 307, 308].includes(res.statusCode)) {
          const location = res.headers.location;
          res.destroy();
          if (!location) reject(new Error("重定向缺少目标"));
          else resolve({ location });
          return;
        }
        if (res.statusCode < 200 || res.statusCode >= 300 || [204, 205, 206].includes(res.statusCode)) {
          res.destroy();
          reject(new Error(`订阅未返回完整内容（HTTP ${res.statusCode}）`));
          return;
        }
        if (Number(res.headers["content-length"]) > maxBytes) {
          res.destroy();
          reject(new Error("订阅响应超过大小限制"));
          return;
        }
        let length = 0;
        const chunks = [];
        res.on("data", (chunk) => {
          length += chunk.length;
          if (length > maxBytes) {
            reject(new Error("订阅响应超过大小限制"));
            res.destroy();
          } else chunks.push(chunk);
        });
        res.once("end", () => {
          if (!length) reject(new Error("服务器未返回订阅内容"));
          else resolve({ body: Buffer.concat(chunks, length) });
        });
      },
    );
    subscriptionRequests.add(request);
    request.once("close", () => subscriptionRequests.delete(request));
    request.once("timeout", () => request.destroy(new Error("订阅请求超时")));
    request.once("error", reject);
  });
}
async function safeFetchExternal(
  raw,
  { maxBytes = 4 * 1024 * 1024, headers = {}, timeout = 20000 } = {},
) {
  let url = httpUrl(raw, true);
  for (let i = 0; i < 6; i++) {
    const response = await publicSubscriptionFetch(url, headers, timeout, maxBytes);
    if (response.body) return response.body;
    // Every hop goes through the same public hostname, DNS and address checks.
    try { url = httpUrl(new URL(response.location, url).href, true); }
    catch { throw new Error("订阅重定向至不安全地址"); }
  }
  throw new Error("订阅重定向次数过多");
}
async function saveProfiles() {
  await fsp.mkdir(dataPath("profiles"), { recursive: true });
  for (const p of state.profiles)
    atomicJson(dataPath("profiles", `${p.id}.json`), p);
}
function loadProfiles() {
  const dir = dataPath("profiles");
  try {
    state.profiles = fs
      .readdirSync(dir)
      .filter((n) => n.endsWith(".json"))
      .slice(0, 80)
      .map((n) => {
        const p = JSON.parse(fs.readFileSync(path.join(dir, n), "utf8"));
        if (
          !p ||
          typeof p.id !== "string" ||
          typeof p.name !== "string" ||
          !Array.isArray(p.nodes) ||
          !p.nodes.length
        )
          throw new Error("invalid");
        return p;
      });
  } catch (error) {
    if (error.code !== "ENOENT")
      console.error("Failed to load profile metadata:", error.message);
  }
}
function resolvedAppearance() {
  return state.settings.theme === "dark" ||
    (state.settings.theme === "system" && nativeTheme.shouldUseDarkColors)
    ? "dark" : "light";
}
function applyTheme() {
  // This changes prefers-color-scheme and native controls, not arbitrary website CSS.
  // Avoid assigning themeSource from the `updated` handler unless it actually changed.
  if (nativeTheme.themeSource !== state.settings.theme) nativeTheme.themeSource = state.settings.theme;
  const dark = resolvedAppearance() === "dark";
  if (mainWindow && !mainWindow.isDestroyed())
    mainWindow.setBackgroundColor(dark ? "#202630" : "#e8ecf2");
  for (const tab of state.tabs) {
    if (tab.view && !tab.view.webContents.isDestroyed())
      tab.view.setBackgroundColor(dark ? "#202630" : "#ffffff");
  }
}
function webpageDevToolsTarget() {
  const tab = activeTab();
  const wc = tab?.view?.webContents;
  if (!tab || tab.isPrivate || tab.error || !wc ||
      wc === mainWindow?.webContents || wc.isDestroyed() ||
      !validTabUrl(tab.url) || wc.getURL() !== tab.url || wc.isLoadingMainFrame?.()) return null;
  return wc;
}
function openPageDevTools(point) {
  if (!state.settings.developerMode) throw new Error("请先在设置中开启开发者模式");
  const wc = webpageDevToolsTarget();
  if (!wc) throw new Error("只能检查当前已打开的普通网页，不能检查首页或浏览器界面");
  wc.openDevTools({ mode: "detach" });
  if (Number.isInteger(point?.x) && Number.isInteger(point.y)) wc.inspectElement(point.x, point.y);
  return null;
}
function closePageDevTools() {
  for (const tab of state.tabs) {
    const wc = tab.view?.webContents;
    if (wc && !wc.isDestroyed() && wc.isDevToolsOpened()) wc.closeDevTools();
  }
}
// Bind at menu creation, before a confirmation dialog or a source request can outlive the page.
function pageToolTarget() {
  const wc = webpageDevToolsTarget();
  if (!wc) return null;
  const tab = activeTab();
  const binding = { tabId: tab.id, expectedUrl: tab.url, documentRevision: tab.documentRevision ?? 0, viewportRevision };
  return () => {
    if (shutdownPhase !== "running" || !mainWindow || mainWindow.isDestroyed() || wc !== webpageDevToolsTarget() ||
        wc !== currentPage(activeTab(), viewportRevision, binding)) throw new Error("网页已变化，请重新操作");
    return wc;
  };
}
let developerPromptOpen = false;
async function requestPageTool(tool, target = pageToolTarget(), point) {
  if (!target) return notify("请先打开一个普通 HTTP(S) 网页");
  try {
    const wc = target();
    if (tool === "source") {
      await showPageSource(mainWindow, wc, target);
      return;
    }
    if (!state.settings.developerMode) {
      if (developerPromptOpen) return;
      developerPromptOpen = true;
      try {
        const choice = await dialog.showMessageBox(mainWindow, {
          type: "warning", title: "开启开发者模式？", message: `开启开发者模式并检查 ${new URL(wc.getURL()).host}？`,
          detail: "开发者工具可以读取和修改网页内容，包括登录信息。请勿粘贴或运行陌生人提供的代码。\n\n开启后将保留此设置，可在「设置 → 高级与关于」中关闭。",
          buttons: ["取消", "开启并检查"], defaultId: 0, cancelId: 0, noLink: true,
        });
        if (choice.response !== 1) return;
        target();
        await dispatch("settings", { developerMode: true });
        target();
      } finally { developerPromptOpen = false; }
    }
    openPageDevTools(point);
  } catch {
    notify(tool === "source" ? "无法查看网页源代码，请确认网页已加载且未发生跳转" : "无法检查当前网页，请重新操作");
  }
}
function developerShortcut(event, input) {
  if (input.alt || input.isComposing) return false;
  const key = input.key.toLowerCase();
  const modifier = input.control || input.meta;
  const source = modifier && !input.shift && key === "u";
  if (!source && !(key === "f12" && !modifier && !input.shift) && !(modifier && input.shift && key === "i")) return false;
  event.preventDefault();
  if (!input.isAutoRepeat) void requestPageTool(source ? "source" : "inspect");
  return true;
}
let snapshotTimer;
function publishSnapshotSoon() {
  if (!snapshotTimer) snapshotTimer = setTimeout(() => {
    snapshotTimer = null;
    emitSnapshot();
  }, 120);
}
function changeZoom(tab, zoom) {
  const sites = zoomFor(tab);
  sites.update(tab.url, zoom, tab.isPrivate ? undefined : rows => atomicJson(dataPath('site-zoom.json'), rows));
  // A setting is shared by all pages in this partition, not by the chrome.
  for (const other of state.tabs) if (zoomFor(other) === sites) sites.apply(other);
  emitSnapshot();
}
function pageShortcut(event, input) {
  if (!(input.control || input.meta) || input.alt || input.isComposing) return false;
  const key = input.key.toLowerCase();
  const tab = activeTab();
  if (key === 'b' && input.shift) {
    event.preventDefault();
    if (!input.isAutoRepeat) {
      void dispatch('settings', { bookmarkBar: state.settings.bookmarkBar === false }).catch(error => notify(error.message));
    }
    return true;
  }
  if (key === 't' && input.shift) {
    event.preventDefault();
    if (!input.isAutoRepeat) {
      try { reopenTab(); send({ type: 'ui', command: 'showTab' }); }
      catch (error) { notify(error.message); }
    }
    return true;
  }
  if (key === 'f' && !input.shift) {
    event.preventDefault();
    mainWindow.webContents.focus();
    send({ type: 'ui', command: 'find' });
    return true;
  }
  if (['+', '=', '-', '0'].includes(key)) {
    event.preventDefault();
    const wc = tab?.view?.webContents;
    if (!tab?.error && wc && !wc.isDestroyed() && !wc.isLoadingMainFrame() &&
        validTabUrl(tab.url) && wc.getURL() === tab.url) {
      try {
        const current = zoomFor(tab).get(tab.url);
        changeZoom(tab, key === '0' ? 100 : clamp(current + (key === '-' ? -10 : 10), 50, 200));
      } catch { notify('无法更改网站缩放'); }
    }
    return true;
  }
  return false;
}
function createMicaMenu() {
  const template = [
    {
      label: "Mica",
      submenu: [
        {
          label: "关于 Mica",
          click: () => {
            notify(`Mica ${app.getVersion()} · GPL-3.0`);
          },
        },
        { type: "separator" },
        { role: "quit" },
      ],
    },
    {
      label: "文件",
      submenu: [
        {
          label: "新建标签页",
          accelerator: "CmdOrCtrl+T",
          click: () => requestNewTab(),
        },
        {
          label: "新建无痕标签页",
          accelerator: "CmdOrCtrl+Shift+N",
          click: () => void newTab(undefined, true).then(() => send({ type: "ui", command: "showTab" }), error => notify(error.message)),
        },
        { type: "separator" },
        {
          label: "关闭标签页",
          accelerator: "CmdOrCtrl+W",
          click: () => closeTab(state.activeId),
        },
      ],
    },
    {
      label: "编辑",
      submenu: [
        { role: "undo" },
        { role: "redo" },
        { type: "separator" },
        { role: "cut" },
        { role: "copy" },
        { role: "paste" },
        { role: "selectAll" },
      ],
    },
    {
      label: "浏览",
      submenu: [
        {
          label: "后退",
          accelerator: "Alt+Left",
          click: () => navigation("back"),
        },
        {
          label: "前进",
          accelerator: "Alt+Right",
          click: () => navigation("forward"),
        },
        {
          label: "刷新",
          accelerator: "CmdOrCtrl+R",
          click: () => navigation("reload"),
        },
        { type: "separator" },
        {
          label: "下载",
          accelerator: "CmdOrCtrl+J",
          click: () => {
            send({ type: "toast", message: "已打开下载中心" });
            send({ type: "ui", command: "downloads" });
          },
        },
      ],
    },
    {
      label: "查看",
      submenu: [
        { role: "togglefullscreen" },
        { type: "separator" },
        { label: "查看网页源代码", accelerator: "CmdOrCtrl+U", click: () => void requestPageTool("source") },
        {
          label: state.settings.developerMode ? "当前网页开发者工具" : "开启开发者模式并检查…",
          accelerator: "CmdOrCtrl+Shift+I",
          click: () => void requestPageTool("inspect"),
        },
      ],
    },
  ];
  return Menu.buildFromTemplate(template);
}
function configurePermissions(ses) {
  sites.configure(ses);
  ses.on("will-download", (_event, item, webContents) => {
    if (!state.tabs.some((t) => t.view?.webContents === webContents)) {
      item.cancel();
      return;
    }
    const url = item.getURL();
    const name = item.getFilename();
    item.cancel();
    void addDownload(url, {
      name,
      referrer: webContents.getURL(),
      userAgent: webContents.getUserAgent(),
    }).catch((error) => notify(error.message));
  });
}
let privateGroup = null, lastNormalId = "";
let proxyConfig = { mode: "system" };
let networkChange = null;
let proxyConnection = null, proxyCancellation = null;
let startupProxyTarget = null;
function networkBlocked() { return !!(state.proxy.blocked || state.proxy.connecting); }
function installFilter(ses) {
  ses.webRequest.onBeforeRequest({ urls: ["http://*/*", "https://*/*", "ws://*/*", "wss://*/*"] }, (request, respond) => {
    if (networkBlocked()) return respond({ cancel: true });
    const id = request.webContentsId ?? request.webContents?.id;
    const tab = id == null ? null : state.tabs.find(t => t.view?.webContents.id === id);
    // Do not filter updates, the download service, the trusted UI, or main navigations.
    if (!tab || request.resourceType === "mainFrame") return respond({});
    let cancel = false;
    try {
      const top = new URL(tab.url).hostname;
      cancel = adFilter.blocks(top, new URL(request.url).hostname, false, tab.pausedHost);
    } catch { /* A request without a valid host is outside the DNS policy. */ }
    if (cancel) {
      tab.blockedCount = (tab.blockedCount || 0) + 1;
      if (tab.id === state.activeId) publishSnapshotSoon();
    }
    respond({ cancel });
  });
}
function configurePrivateProxy(group) {
  const config = proxyConfig;
  const apply = () => group.session.setProxy(config);
  group.ready = group.ready.then(apply, apply);
  // A failed configuration is surfaced on navigation. Never retry in the normal partition.
  group.ready.catch(() => {});
  return group.ready;
}
async function setBrowserProxy(config) {
  translations.cancelAll();
  proxyConfig = config;
  const results = await Promise.allSettled([partition?.setProxy(config), privateGroup && configurePrivateProxy(privateGroup)]);
  const failed = results.find(row => row.status === 'rejected');
  if (failed) throw failed.reason;
}

function configureResolver(strict) {
  if (strictResolver === strict) return;
  app.configureHostResolver(resolverOptions(strict));
  strictResolver = strict;
}
async function resetNetworkPools() {
  await Promise.all([partition, privateGroup?.session].filter(Boolean).flatMap(ses =>
    [ses.closeAllConnections(), ses.clearHostResolverCache()]));
}
function pauseNetworkJobs() {
  translations.cancelAll();
  for (const request of subscriptionRequests) request.destroy(new Error(NETWORK_BLOCKED));
  const ids = downloadManager?.items.filter(item => ['downloading', 'queued'].includes(item.status)).map(item => item.id);
  if (ids?.length) return downloadManager.batch(ids, 'pause');
}
function lockFile() { return dataPath('proxy-lock.json'); }
function proxyResumeFile() { return dataPath('proxy-resume.json'); }
function lockNetwork(profileId, status, connecting = false) {
  state.proxy = { enabled: false, status, coreAvailable: fs.existsSync(coreExecutable()),
    profileId, blocked: !connecting, connecting };
  emitSnapshot();
}
async function isolateNetwork() {
  const results = await Promise.allSettled([pauseNetworkJobs(), setBrowserProxy(BLOCKED_ROUTE), resetNetworkPools()]);
  if (results.some(r => r.status === 'rejected')) throw new Error('无法隔离现有网络连接，已停止加载');
}
async function restoreSystemProxy(status) {
  await setBrowserProxy({ mode: 'system' });
  configureResolver(false);
  await resetNetworkPools();
  fs.rmSync(lockFile(), { force: true });
  state.proxy = { enabled: false, status, coreAvailable: fs.existsSync(coreExecutable()) };
  activeProxyProfile = null;
  activeProxyNode = '';
  emitSnapshot();
}
async function handleProxyLoss(status) {
  lockNetwork(state.proxy.profileId, status);
  await isolateNetwork();
  if (state.settings.proxyKillSwitch === false) {
    await restoreSystemProxy(status);
    notify(`${status}，已恢复系统网络设置。`, true);
  }
}
async function checkNetworkPrivacy() {
  const proxy = state.proxy, group = privateGroup;
  const blocked = networkBlocked();
  // Only resolve synthetic URLs against a fixed rule. A system PAC script can
  // initiate DNS, so never evaluate it on behalf of a local self-check.
  const inspectRoute = async ses => {
    if (!ses) return 'idle';
    if (proxyConfig.mode !== 'fixed_servers') return blocked || proxy.enabled ? 'failed' : 'system';
    if (!blocked && !proxy.enabled) return 'dnsOnly';
    if (!await routeMatches(ses, blocked ? 1 : proxyPort)) return 'failed';
    return blocked ? 'blocked' : 'proxy';
  };
  const [normal, privateRoute, core] = await Promise.all([
    inspectRoute(partition), inspectRoute(group?.session),
    proxy.enabled ? sendController('GET', '/proxies/Mica').then(row => row?.now === proxy.node, () => false) : null,
  ]);
  if (proxy !== state.proxy || group !== privateGroup) throw new Error('连接状态已变化，请重新自检');
  return { normal, private: privateRoute, core, rtc: inspectWebRTC(state.tabs),
    quicOff: app.commandLine.hasSwitch('disable-quic'),
    secureDns: strictResolver && app.commandLine.hasSwitch('dns-prefetch-disable'),
    armed: fs.existsSync(lockFile()), checkedAt: Date.now() };
}
function beginPrivateGroup() {
  if (privateGroup) return;
  const ses = session.fromPartition(`mica-private-${crypto.randomUUID()}`, { cache: false });
  if (ses.isPersistent() || ses === partition) throw new Error("无法建立独立内存会话");
  ses.setPermissionCheckHandler((wc, permission, origin, details) => isClipboardWritePermission(permission) ||
    permission === 'fullscreen' && pageFullscreen.permit(wc, details, origin, ses));
  ses.setPermissionRequestHandler((wc, permission, reply, details) => reply(isClipboardWritePermission(permission) ||
    permission === 'fullscreen' && pageFullscreen.permit(wc, details, undefined, ses)));
  ses.on("will-download", (event) => {
    event.preventDefault();
    notify("无痕页不保存下载记录，请切换到普通标签页再下载");
  });
  installFilter(ses);
  privateGroup = { session: ses, ready: Promise.resolve(), zoom: new SiteZoom() };
  configurePrivateProxy(privateGroup);
}
let lastPrivateCleanup = Promise.resolve();
function retirePrivateGroup() {
  if (!privateGroup || state.tabs.some(t => t.isPrivate)) return;
  const ses = privateGroup.session;
  privateGroup = null;
  // Rotate first. A synchronous failure in one operation must not skip the others.
  const cleanup = Promise.allSettled([
    async () => ses.webRequest.onBeforeRequest((_details, reply) => reply({ cancel: true })),
    async () => ses.clearData(),
    async () => ses.clearAuthCache(),
    async () => ses.closeAllConnections(),
  ].map(run => run())).then(results => {
    const ok = results.every(r => r.status === "fulfilled");
    if (!ok) {
      if (shutdownPhase === "running") notify("无痕会话已隔离，请退出浏览器以释放剩余内存", true);
      else console.error("MICA_PRIVATE_CLEANUP_FAILED");
    }
    return ok;
  });
  lastPrivateCleanup = cleanup;
  privateCleanupTasks.add(cleanup);
  const done = () => privateCleanupTasks.delete(cleanup);
  void cleanup.then(done, done);
}
function disposeTabView(tab) {
  pageFullscreen.exit(tab);
  credentialSubmissions.clear(tab);
  pageFind.stop(tab);
  translations.cancel(tab, true);
  userScriptNonces.delete(tab.id);
  userScriptCommands.delete(tab.id);
  userScriptPolling.delete(tab.id);
  const wc = tab.view?.webContents;
  if (windowViews.delete(tab.id) && mainWindow && !mainWindow.isDestroyed()) {
    try { mainWindow.contentView.removeChildView(tab.view); } catch { /* Window already detached. */ }
  }
  if (wc && !wc.isDestroyed()) wc.close({ waitForBeforeUnload: false });
}
async function drainPrivateSessions() {
  // Menu Quit runs before the window closes. Window-first shutdown has already
  // retired the group. Neither path should activate a lazy tab or create a home.
  const removed = state.tabs.filter(t => t.isPrivate);
  if (removed.length) {
    state.tabs = state.tabs.filter(t => !t.isPrivate);
    if (!activeTab()) state.activeId = (state.tabs.find(t => t.id === lastNormalId) || state.tabs[0])?.id || "";
    for (const tab of removed) {
      try { disposeTabView(tab); } catch { console.error("MICA_PRIVATE_VIEW_CLOSE_FAILED"); }
    }
  }
  retirePrivateGroup();
  if (!privateCleanupTasks.size) return;
  // No new sessions can start in the closing phase. Include earlier rotations.
  let timer;
  try {
    await Promise.race([
      Promise.allSettled([...privateCleanupTasks]),
      new Promise(resolve => {
        timer = setTimeout(() => {
          console.error("MICA_PRIVATE_CLEANUP_TIMEOUT");
          resolve();
        }, PRIVATE_CLEANUP_TIMEOUT_MS);
      }),
    ]);
  } finally { clearTimeout(timer); }
}
async function initializePartition() {
  partition = session.fromPartition(WEB_PARTITION, { cache: true });
  configurePermissions(partition);
  installFilter(partition);
  const guarded = fs.existsSync(lockFile());
  const saved = guarded ? loadJson(lockFile(), null) : null;
  const resume = require('./proxy-resume.cjs').readProxyResume(proxyResumeFile(), state.profiles, saved);
  startupProxyTarget = resume.target;
  // Establish isolation before any restored tab or external link can load.
  if (guarded || resume.requested) {
    const profile = startupProxyTarget?.profile || state.profiles.find(p => p.id === saved?.profileId);
    if (guarded || !startupProxyTarget) state.settings.proxyKillSwitch = true;
    lockNetwork(profile?.id, startupProxyTarget ? '准备恢复上次代理连接' : '上次代理连接已结束', !!startupProxyTarget);
    configureResolver(state.settings.proxyDnsProtection);
    await isolateNetwork();
  } else await setBrowserProxy(proxyConfig);
}
async function restoreProxyConnection() {
  const target = startupProxyTarget;
  startupProxyTarget = null;
  if (!target || shutdownPhase !== 'running') return;
  const change = startCore(target.profile, target.node, undefined, true);
  networkChange = change;
  try { await change; }
  catch {
    if (shutdownPhase === 'running' && networkBlocked())
      lockNetwork(target.profile.id, '自动重连失败，请检查网络后重新连接');
  } finally {
    if (networkChange === change) networkChange = null;
  }
}
function attachView(tab) {
  if (!mainWindow || mainWindow.isDestroyed()) return;
  const wv = new WebContentsView({
    webPreferences: {
      ...(tab.isPrivate ? { session: privateGroup.session, devTools: false } : { partition: WEB_PARTITION }),
      preload: path.join(__dirname, "page-preload.cjs"),
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
      experimentalFeatures: false,
      webgl: true,
      backgroundThrottling: false,
      disableHtmlFullscreenWindowResize: true,
      spellcheck: !tab.isPrivate,
    },
  });
  const wc = wv.webContents;
  // Existing peer connections can outlive a proxy switch. Protect every view from creation.
  protectWebRTC(wc);
  tab.view = wv;
  wv.setBackgroundColor(resolvedAppearance() === "dark" ? "#202630" : "#ffffff");
  let lastVisit, iconRevision;
  function updateVisitTitle() {
    // did-navigate often fires before the document has a title. Only update
    // the original visit, not a newer visit in another tab or a deleted row.
    if (lastVisit && lastVisit.url === tab.url && lastVisit.title !== tab.title && state.history.includes(lastVisit)) {
      lastVisit.title = tab.title;
      state.historyRevision++;
      scheduleHistory();
      publishSnapshotSoon();
    }
  }
  // Only ordinary pages can opt into debugging. Private views disable it at creation.
  // Ignore callbacks held by a retired view after a background page is put to sleep.
  const onPage = (event,fn)=>wc.on(event,(...args)=>{ if (tab.view===wv) return fn(...args); });
  onPage('enter-html-full-screen', () => pageFullscreen.enter(tab, wv));
  onPage('leave-html-full-screen', () => pageFullscreen.leave(tab, wv));
  onPage("did-start-navigation", details => {
    if (!details.isMainFrame) return;
    pageFind.stop(tab);
    translations.cancel(tab, !details.isSameDocument);
    if (!details.isSameDocument) {
      pageFullscreen.exit(tab);
      tab.documentRevision = (tab.documentRevision ?? 0) + 1;
      tab.blockedCount = 0;
      userScriptCommands.delete(tab.id);
      if (activeTab() === tab) publishSnapshotSoon();
    }
  });
  onPage("found-in-page", (_event, result) => {
    if (activeTab() === tab) pageFind.found(tab, result);
  });
  onPage("audio-state-changed", () => {
    if (tab.view === wv) emitSnapshot();
  });
  onPage("context-menu", (_event, params) => {
    if (tab !== activeTab() || !validTabUrl(tab.url) || wc.getURL() !== tab.url) return;
    const target = pageToolTarget();
    const openSafe = (value, isPrivate) => {
      try { if (value) requestNewTab(value, isPrivate); }
      catch { notify("无法打开该地址"); }
    };
    const template = contextMenuTemplate(params, {
      isPrivate: !!tab.isPrivate,
      privateAvailable: state.privateAvailable,
      developerMode: state.settings.developerMode,
      pageToolsAvailable: !!target,
      canGoBack: !!wc.navigationHistory?.canGoBack(),
      canGoForward: !!wc.navigationHistory?.canGoForward(),
      title: tab.title,
      searchSelection: (text) => {
        try {
          const url = selectionSearchUrl(text, state.settings.searchEngine, state.settings.searchTemplate);
          recordSearchQueries(text, !!tab.isPrivate);
          openSafe(url, !!tab.isPrivate);
        } catch { notify("无法搜索所选文字"); }
      },
      translateSelection: () => { if (target && !tab.isPrivate) send({ type: 'ui', command: 'translateSelection' }); },
      translatePage: () => { if (target && !tab.isPrivate) send({ type: 'ui', command: 'translate' }); },
      openLink: (url, isPrivate) => openSafe(url, isPrivate),
      copy: (text) => {
        try { clipboard.writeText(String(text).slice(0, MAX_COPY)); }
        catch { notify("无法复制到剪贴板"); }
      },
      bookmarkLink: (url, title) => {
        try {
          if (!url) return;
          addBookmark({ url, title: typeof title === "string" ? title.slice(0, 160) : undefined });
          notify(state.bookmarks.some(b => b.url === url) ? "已移除收藏。" : "已添加到收藏。");
        } catch (error) { notify(error.message || "无法收藏该链接"); }
      },
      download: (url) => {
        void addDownload(url, { referrer: tab.url, userAgent: wc.getUserAgent() })
          .catch((error) => notify(error.message || "图片下载失败"));
      },
      back: () => { try { wc.navigationHistory.goBack(); } catch {} },
      forward: () => { try { wc.navigationHistory.goForward(); } catch {} },
      reload: () => { if (!wc.isDestroyed()) wc.reload(); },
      savePage: (format) => {
        void dispatch("savePage", {
          tabId: tab.id, expectedUrl: tab.url, viewportRevision,
          documentRevision: tab.documentRevision ?? 0, format,
        }).catch((error) => notify(error.message || "保存未完成"));
      },
      viewSource: () => requestPageTool("source", target),
      devTools: (x, y) => requestPageTool("inspect", target, { x, y }),
    });
    if (template.length) Menu.buildFromTemplate(template).popup({ window: mainWindow });
  });
  onPage("devtools-opened", () => {
    if (!state.settings.developerMode || wc !== webpageDevToolsTarget()) wc.closeDevTools();
  });
  wc.setWindowOpenHandler(({ url }) => {
    if (state.tabs.includes(tab) && validTabUrl(url)) requestNewTab(url, !!tab.isPrivate);
    else if (externalSchemeUrl(url)) void requestExternalOpen(url, tab);
    return { action: "deny" };
  });
  onPage("will-navigate", (event, url) => {
    if (!validTabUrl(url)) {
      event.preventDefault();
      if (externalSchemeUrl(url)) void requestExternalOpen(url, tab);
      else if (!url.startsWith("about:")) notify("安全保护：只允许加载 HTTP／HTTPS 网页。");
    }
  });
  onPage("will-redirect", (event, url) => {
    if (!validTabUrl(url)) {
      event.preventDefault();
      if (externalSchemeUrl(url)) void requestExternalOpen(url, tab);
      else if (!url.startsWith("about:")) notify("已阻止跳转至不安全或本地地址。");
    }
  });
  onPage("did-start-loading", () => {
    if(tab.url==='mica://newtab')return;
    tab.loading = true;
    tab.error = "";
    if (tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("did-stop-loading", () => {
    if(tab.url==='mica://newtab')return;
    tab.loading = false;
    if (!tab.error) tab.title = (wc.getTitle() || tab.title || hostLabel(tab.url)).slice(0,160);
    if (!tab.error) updateVisitTitle();
    if (!tab.isPrivate && !tab.error && tab.documentRevision && iconRevision !== tab.documentRevision) {
      iconRevision = tab.documentRevision;
      void requestIcon(tab, wc, send);
    }
    if (tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("page-title-updated", (_e, title) => {
    if(tab.url==='mica://newtab' || tab.error)return;
    tab.title = (title || tab.title || hostLabel(tab.url)).slice(0, 160);
    updateVisitTitle();
    if (tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("did-navigate", (_e, url) => {
    if(tab.url==='mica://newtab' || !state.tabs.includes(tab))return;
    pageFind.stop(tab);
    tab.url = validTabUrl(url) ? url : tab.url;
    zoomFor(tab)?.apply(tab);
    tab.title = (wc.getTitle() || hostLabel(url)).slice(0,160);
    tab.error = "";
    lastVisit = undefined;
    if (!tab.isPrivate && url && validTabUrl(url)) {
      const result = browserHistory.recordVisit(state.history, { url, title: tab.title, time: Date.now() });
      state.history = result.rows;
      lastVisit = result.visit;
      state.historyRevision++;
      scheduleHistory();
      saveSessionState();
    }
    if (!tab.isPrivate || tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("did-navigate-in-page", (_e, url, isMainFrame) => {
    if (isMainFrame && tab.url!=='mica://newtab' && validTabUrl(url)) {
      if (tab.url !== url) pageFind.stop(tab);
      tab.url = url;
      if (tab.id === state.activeId) publishSnapshotSoon();
    }
  });
  onPage("did-fail-load", (_e, errorCode, description, url, isMainFrame) => {
    if (!isMainFrame || errorCode === -3 || tab.url==='mica://newtab') return;
    pageFullscreen.exit(tab);
    tab.loading = false;
    tab.error = networkBlocked() ? NETWORK_BLOCKED :
      errorCode === -105
        ? "无法解析此网站地址，请检查网络或代理设置。"
        : errorCode === -106
          ? "网络连接已断开。"
          : errorCode === -21
            ? "与网站的连接中断，请稍后重试。"
            : `无法加载此网页（${String(description || "网络错误").slice(0, 100)}）`;
    if (tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("render-process-gone", (_e, details) => {
    pageFullscreen.exit(tab);
    tab.loading = false;
    tab.error =
      details.reason === "crashed"
        ? "网页渲染进程异常，请重新载入。"
        : `网页渲染进程已退出（${details.reason}）。`;
    if (tab.id === state.activeId) publishSnapshotSoon();
  });
  onPage("will-prevent-unload", (event) => {
    event.preventDefault();
  });
  onPage("before-input-event", (event, input) => {
    if (input.type !== "keyDown" || activeTab() !== tab) return;
    if (input.key === 'Escape' && pageFullscreen.exit(tab)) { event.preventDefault(); return; }
    const key = input.key.toLowerCase();
    if (input.key === 'F12' || (input.control || input.meta) && !input.alt &&
        ((!input.shift && ['l','f','h','j','u'].includes(key)) || input.shift && ['o','i','j','t'].includes(key))) pageFullscreen.exit(tab);
    if (developerShortcut(event, input) || pageShortcut(event, input)) return;
    if ((input.control || input.meta) && !input.alt) {
      const key = input.key.toLowerCase();
      if ((key === 'h' && !input.shift) || (key === 'o' && input.shift)) {
        event.preventDefault();
        mainWindow.webContents.focus();
        send({type:'ui', command:key === 'h' ? 'history' : 'bookmarks'});
        return;
      }
      if (key === 'd' && !input.shift) {
        event.preventDefault();
        void addBookmark().catch(error => notify(error.message));
        return;
      }
    }
    if ((input.control || input.meta) && input.key.toLowerCase() === "l") {
      event.preventDefault();
      mainWindow.webContents.focus();
      send({ type: "ui", command: "focusAddress" });
      return;
    }
    if (input.key === "Escape") {
      send({ type: "ui", command: "escape" });
      return;
    }
    if ((input.control || input.meta) && input.key.toLowerCase() === "r") {
      event.preventDefault();
      void flushUserScriptTab(tab);
      wc.reload();
    }
    if (input.alt && input.key === "ArrowLeft") {
      event.preventDefault();
      void flushUserScriptTab(tab);
      wc.navigationHistory.goBack();
    }
    if (input.alt && input.key === "ArrowRight") {
      event.preventDefault();
      void flushUserScriptTab(tab);
      wc.navigationHistory.goForward();
    }
  });
  onPage("destroyed", () => { pageFullscreen.exit(tab); windowViews.delete(tab.id); });
  onPage("did-finish-load", () => {
    if (tab.id === state.activeId) positionViews();
    // Chromium can still report isLoadingMainFrame() during did-finish-load;
    // defer to did-stop-loading below, which also covers full document reloads.
  });
  onPage("did-stop-loading", () => { void injectUserScripts(tab); });
  onPage("did-finish-load", () => {
    void wc.setVisualZoomLevelLimits(1, 3).catch(() => {});
  });
  return wv;
}
function hostLabel(value) {
  try {
    return new URL(value).hostname.replace(/^www\./, "");
  } catch {
    return "新标签页";
  }
}
function activeTab() {
  return state.tabs.find((t) => t.id === state.activeId);
}
function checkCredentialPage(tab, focused, recordUrl) {
  if (state.credentialsLocked) throw new Error('密码本已锁定');
  const origin = credentialStoreLib.credentialOrigin(tab.url);
  if (!origin || (recordUrl !== undefined && credentialStoreLib.credentialOrigin(recordUrl) !== origin))
    throw new NativeActionError('PERMISSION_DENIED', '只能在完全匹配的 HTTPS 网站或 HTTP 本机回环地址使用密码本');
  if (focused && (!tab.visible || !mainWindow?.isFocused() || mainWindow.isMinimized()))
    throw new Error('请先切换到当前网页');
}
async function runCredentialForm(tab, wc, isCurrent, action, focused, row) {
  checkCredentialPage(tab, focused, row?.url);
  if (credentialRequests.has(wc)) throw new Error('正在处理另一个表单操作');
  const data = row ? { username: row.username, password: row.password } : null;
  const code = `${credentialForm}(${JSON.stringify(action)},${JSON.stringify(tab.url)},${focused},${JSON.stringify(data)})`;
  if (action !== 'hint') credentialRequests.add(wc);
  try {
    const result = await wc.executeJavaScriptInIsolatedWorld(618, [{ code }]);
    if (!isCurrent()) throw new Error();
    return result;
  } catch {
    throw new Error('网页已变化或表单不可用，请重试');
  } finally {
    if (action !== 'hint') credentialRequests.delete(wc);
  }
}
function positionViews() {
  if (!mainWindow || mainWindow.isDestroyed() || !mainWindow.contentView)
    return;
  const current = activeTab();
  for (const tab of state.tabs) {
    if (!tab.view) continue;
    if (
      tab === current &&
      tab.visible &&
      tab.url !== "mica://newtab" &&
      tab.bounds?.width > 0 &&
      tab.bounds?.height > 0
    ) {
      if (!windowViews.has(tab.id))
        mainWindow.contentView.addChildView(tab.view);
      windowViews.set(tab.id, true);
      const b = pageFullscreen.bounds(tab) || tab.bounds;
      const old = tab.view.getBounds();
      if (b && b.width > 0 && b.height > 0 && ['x','y','width','height'].some(key => old[key] !== b[key]))
        tab.view.setBounds({
          x: b.x,
          y: b.y,
          width: b.width,
          height: b.height,
        });
    } else if (windowViews.has(tab.id)) {
      mainWindow.contentView.removeChildView(tab.view);
      windowViews.delete(tab.id);
    }
  }
}
// Browser panels detach the active page view while covering it, but CDP
// screenshots only render attached views. Re-attach the view for the capture
// and let positionViews() restore the panel layout right afterwards.
function attachViewForCapture(tab) {
  if (!mainWindow || mainWindow.isDestroyed() || !tab?.view || windowViews.has(tab.id))
    return () => {};
  try {
    mainWindow.contentView.addChildView(tab.view);
    windowViews.set(tab.id, true);
    const b = tab.bounds;
    if (b && b.width > 0 && b.height > 0)
      tab.view.setBounds({ x: b.x, y: b.y, width: b.width, height: b.height });
  } catch {
    return () => {};
  }
  return () => {
    if (mainWindow && !mainWindow.isDestroyed()) positionViews();
  };
}
async function navigateTab(tab, input) {
  if (!tab) throw new Error("没有活动标签页");
  pageFullscreen.exit(tab);
  if (!tab.isPrivate && tab.view && tab.url !== "mica://newtab" && userScriptNonces.get(tab.id)?.size) {
    try { await flushUserScriptTab(tab); } catch {}
  }
  const url = normalizeUrl(
    input,
    state.settings.searchEngine,
    state.settings.searchTemplate,
  );
  recordSearchQueries(input, tab.isPrivate);
  pageFind.stop(tab);
  tab.error = "";
  tab.blockedCount = 0;
  if (url === "mica://newtab") {
    tab.url = url;
    tab.view?.webContents.stop();
    tab.view?.webContents.closeDevTools();
    tab.view?.webContents.loadURL('about:blank').catch(()=>{});
    tab.title = tab.isPrivate ? "无痕标签页" : "新标签页";
    tab.loading = false;
    tab.visible = false;
    positionViews();
    saveSessionState();
    publishSnapshotSoon();
    return;
  }
  if (tab.isPrivate) {
    const group = privateGroup;
    if (!group) throw new Error("无痕会话已结束");
    try {
      let pending;
      do { pending = group.ready; await pending; } while (pending !== group.ready);
    } catch { throw new Error("无痕会话的网络配置失败，已停止导航"); }
    if (group !== privateGroup || !state.tabs.includes(tab) || shutdownPhase !== "running") return;
  }
  tab.url = url;
  tab.loading = true;
  try {
    if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
    if (!tab.view) attachView(tab);
    if (!tab.view) return;
    positionViews();
    await tab.view.webContents.loadURL(url);
  } catch (error) {
    if (!state.tabs.includes(tab) || tab.url !== url || error?.errno === -3 || error?.code === "ERR_ABORTED") return;
    tab.loading = false;
    tab.error = networkBlocked() || error.message === NETWORK_BLOCKED ? NETWORK_BLOCKED : error.message === WEBRTC_ERROR ? WEBRTC_ERROR :
      tab.isPrivate ? "无痕网页加载失败，请检查连接后重试" : String(error.message || "加载失败").slice(0, 180);
    publishSnapshotSoon();
  }
}
function requestNewTab(url, isPrivate = !!activeTab()?.isPrivate) {
  void newTab(url, isPrivate).catch((error) => notify(error.message));
}
async function newTab(url, isPrivate = false) {
  if (shutdownPhase !== "running" || !mainWindow || mainWindow.isDestroyed())
    throw new Error("浏览器正在退出，无法新建标签页");
  if (state.tabs.length >= MAX_SESSION_TABS)
    throw new Error(`最多同时打开 ${MAX_SESSION_TABS} 个标签页`);
  if (isPrivate) beginPrivateGroup();
  const tab = {
    id: crypto.randomUUID(),
    isPrivate,
    title: isPrivate ? "无痕标签页" : "新标签页",
    url: "mica://newtab",
    loading: false,
    visible: true,
    view: null,
    lastActiveAt: Date.now(),
  };
  pageFind.stop(activeTab());
  translations.cancel(activeTab());
  const previous = activeTab();
  pageFullscreen.exit(previous);
  if (previous) previous.lastActiveAt = Date.now();
  state.tabs.push(tab);
  state.activeId = tab.id;
  viewportRevision++;
  if (isPrivate && !url) mainWindow.webContents.focus();
  // Home is rendered by the trusted UI; create a native view only on HTTP(S) navigation.
  positionViews();
  if (url) await navigateTab(tab, url);
  // A popup's loadURL may settle after its tab or the whole window has closed.
  if (!state.tabs.includes(tab)) return tab.id;
  saveSessionState();
  emitSnapshot();
  return tab.id;
}
function switchTab(id) {
  const tab = state.tabs.find((t) => t.id === id);
  if (!tab) throw new Error("标签页不存在");
  pageFind.stop(activeTab());
  translations.cancel(activeTab());
  const previous = activeTab();
  if (previous !== tab) pageFullscreen.exit(previous);
  if (previous && previous.id !== id) {
    credentialSubmissions.clear(previous);
    previous.lastActiveAt = Date.now();
    void flushUserScriptTab(previous);
  }
  state.activeId = id;
  // Old bounds may belong to a page hidden behind a panel. Require a fresh
  // viewport even if rapid A -> B -> A selection coalesces in React.
  viewportRevision++;
  tab.visible = false;
  if (tab.restored && tab.url !== "mica://newtab") {
    tab.restored = false;
    void navigateTab(tab, tab.url);
  }
  positionViews();
  saveSessionState();
  emitSnapshot();
  return null;
}
function arrangeTabs(action, payload) {
  const tab = state.tabs.find(item => item.id === payload.id);
  if (!tab) throw new Error('标签页已关闭，请重新操作');
  let index;
  if (action === 'setTabPinned') {
    if (tab.isPrivate) throw new Error('无痕页不支持固定');
    if (typeof payload.pinned !== 'boolean') throw new Error('固定状态无效');
    if (!!tab.pinned === payload.pinned) return null;
    index = state.tabs.filter(item => item !== tab && item.pinned).length;
    tab.pinned = payload.pinned;
  } else {
    index = state.tabs.findIndex(item => item.id === payload.targetId);
    const target = state.tabs[index];
    if (!target || target === tab || !!target.pinned !== !!tab.pinned)
      throw new Error('请选择同组的其他标签页');
  }
  state.tabs.splice(state.tabs.indexOf(tab), 1);
  state.tabs.splice(index, 0, tab);
  saveSessionState();
  emitSnapshot();
  return null;
}
function reopenTab() {
  if (shutdownPhase !== 'running' || !activeTab() || !mainWindow || mainWindow.isDestroyed())
    throw new Error('浏览器正在退出');
  if (activeTab().isPrivate) throw new Error('无痕页不能恢复普通网页');
  if (state.tabs.length >= MAX_SESSION_TABS) throw new Error(`最多同时打开 ${MAX_SESSION_TABS} 个标签页`);
  const entry = closedTabs.at(-1);
  if (!entry) throw new Error('没有最近关闭的普通网页');
  const split = state.tabs.filter(t => t.pinned).length;
  const index = entry.pinned ? Math.min(split, entry.index) : clamp(entry.index, split, state.tabs.length);
  const tab = { id: crypto.randomUUID(), url: entry.url, title: entry.title, pinned: !!entry.pinned,
    isPrivate: false, loading: false, visible: false, view: null, restored: true, lastActiveAt: Date.now() };
  // Allocate the new view before consuming the entry. Never reuse the old
  // WebContents, its ID, document state or pending callbacks.
  attachView(tab);
  state.tabs.splice(index, 0, tab);
  closedTabs.pop();
  switchTab(tab.id);
  return tab.id;
}
function closeTab(id, allPrivate = false) {
  const i = state.tabs.findIndex((t) => allPrivate ? t.isPrivate : t.id === id);
  if (i < 0) return null;
  const removed = allPrivate ? state.tabs.filter(t => t.isPrivate) : [state.tabs[i]];
  if (!allPrivate && !removed[0].isPrivate && removed[0].url !== 'mica://newtab') {
    const [entry] = serializeSession(removed, id).tabs;
    if (entry) {
      closedTabs.push({ url: entry.url, title: entry.title, pinned: !!entry.pinned, index: i });
      if (closedTabs.length > 10) closedTabs.shift();
    }
  }
  state.tabs = state.tabs.filter(t => !removed.includes(t));
  for (const tab of removed) { void flushUserScriptTab(tab); disposeTabView(tab); }
  retirePrivateGroup();
  if (!state.tabs.length) {
    viewportRevision++;
    const fallback = {
      id: crypto.randomUUID(),
      title: "新标签页",
      url: "mica://newtab",
      loading: false,
      visible: true,
      view: null,
      lastActiveAt: Date.now(),
    };
    state.tabs.push(fallback);
    state.activeId = fallback.id;
  } else if (!activeTab()) {
    const ended = removed[0].isPrivate && !state.tabs.some(t => t.isPrivate);
    const previous = ended && state.tabs.find(t => t.id === lastNormalId);
    return switchTab((previous || state.tabs[Math.max(0, i - 1)]).id);
  }
  // A background close must not reveal the current page under an open panel.
  positionViews();
  saveSessionState();
  emitSnapshot();
  return null;
}
let autoSleepBusy = false;
async function runAutoSleep() {
  if (autoSleepBusy || shutdownPhase !== "running" || !state.settings.autoSleep) return;
  const now = Date.now();
  const candidates = state.tabs.filter(tab => dueForAutoSleep(tab, state.activeId, now, state.settings));
  if (!candidates.length) return;
  autoSleepBusy = true;
  try {
    for (const tab of candidates) {
      if (shutdownPhase !== "running" || !state.settings.autoSleep) break;
      if (!state.tabs.includes(tab) || tab.id === state.activeId || !tab.view || tab.restored) continue;
      const payload = {
        id: tab.id,
        tabId: state.activeId,
        viewportRevision,
        documentRevision: tab.documentRevision ?? 0,
        expectedUrl: tab.url,
      };
      try {
        await flushUserScriptTab(tab);
        await sleepTab(tab, payload, () => shutdownPhase === "running" && viewportRevision === payload.viewportRevision ? activeTab() : null, disposeTabView);
        positionViews(); saveSessionState(); emitSnapshot();
      } catch {
        // The page is in use (form, media, PiP, DevTools…). Retry after another idle interval.
        tab.lastActiveAt = Date.now();
      }
    }
  } finally { autoSleepBusy = false; }
}
function saveSessionState() {
  if (activeTab() && !activeTab().isPrivate) lastNormalId = state.activeId;
  if (state.settings.restoreSession === false || !state.tabs.length) return;
  atomicJson(dataPath("session.json"), serializeSession(state.tabs, lastNormalId));
}
function navigation(command) {
  const tab = activeTab();
  if (!tab) return;
  if (command === "back" && tab.view?.webContents.navigationHistory.canGoBack())
    tab.view.webContents.navigationHistory.goBack();
  else if (
    command === "forward" &&
    tab.view?.webContents.navigationHistory.canGoForward()
  )
    tab.view.webContents.navigationHistory.goForward();
  else if (command === "reload" && (tab.error === NETWORK_BLOCKED || (!tab.view && tab.error === WEBRTC_ERROR)) && validTabUrl(tab.url))
    return navigateTab(tab, tab.url).then(() => null);
  else if (command === "reload") tab.view?.webContents.reload();
  return null;
}
function coreExecutable() {
  return app.isPackaged
    ? path.join(
        process.resourcesPath,
        "mihomo",
        process.platform === "win32" ? "mihomo.exe" : "mihomo",
      )
    : path.resolve(
        __dirname,
        "../resources/mihomo/windows",
        process.platform === "win32" ? "mihomo.exe" : "mihomo",
      );
}
async function waitCore(timeout = 15000, connection) {
  const end = Date.now() + timeout;
  while (Date.now() < end) {
    requireProxyConnection(connection);
    if (!coreProcess || coreProcess.exitCode != null)
      throw new NativeActionError('NETWORK_FAILED', "mihomo 未能启动，请检查安全软件是否拦截程序。");
    try {
      const response = await fetch(
        `http://127.0.0.1:${coreController}/version`,
        {
          headers: { Authorization: `Bearer ${coreSecret}` },
          signal: AbortSignal.timeout(800),
        },
      );
      if (response.ok) return true;
    } catch {}
    requireProxyConnection(connection);
    await new Promise((resolve) => setTimeout(resolve, 250));
  }
  throw new NativeActionError('TIMEOUT', "本地代理启动超时，请查看 mihomo 内核配置。");
}
function requireProxyConnection(connection) {
  if (connection && (connection.cancelled || proxyConnection !== connection))
    throw new NativeActionError('STALE_DOCUMENT', '代理连接已取消');
  if (shutdownPhase !== 'running') throw new NativeActionError('BRIDGE_UNAVAILABLE', '浏览器正在退出');
}
async function cancelProxyConnection() {
  if (proxyCancellation) return proxyCancellation;
  const connection = proxyConnection;
  if (!connection) return null;
  connection.cancelled = true;
  const previous = networkChange;
  const cleanup = (async () => {
    let writeError;
    try {
      atomicJson(proxyResumeFile(), { version: 1, enabled: false });
      atomicJson(lockFile(), { profileId: connection.profileId });
    } catch (error) { writeError = error; }
    lockNetwork(connection.profileId, '正在取消代理连接', true);
    await previous?.catch(() => {});
    lockNetwork(connection.profileId, '已取消连接，保持阻止直连');
    await isolateNetwork();
    if (writeError) throw writeError;
    return null;
  })();
  networkChange = proxyCancellation = cleanup;
  try { return await cleanup; }
  finally {
    if (networkChange === cleanup) networkChange = null;
    if (proxyCancellation === cleanup) proxyCancellation = null;
  }
}
// Ask the OS for two distinct usable ports instead of guessing controller
// ports, which can collide with other apps or Windows' excluded ranges.
async function availableCorePorts(preferred = 0) {
  const net = require('node:net');
  const listeners = [];
  const listen = port => new Promise((resolve, reject) => {
    const probe = net.createServer(socket => socket.destroy());
    probe.once('error', () => reject(new Error('本地代理端口不可用，未启用代理')));
    probe.listen({ host: '127.0.0.1', port, exclusive: true }, () => {
      listeners.push(probe);
      resolve(probe.address().port);
    });
  });
  try { return [await listen(preferred), await listen(0)]; }
  finally { await Promise.all(listeners.map(probe => new Promise(resolve => probe.close(resolve)))); }
}
async function startCore(profile, selected, dnsOverride, restoring = false) {
  const exe = coreExecutable();
  const nodeName = selected || profile.selected || profile.nodes[0].name;
  const chosen = profile.nodes.find((n) => n.name === nodeName);
  if (!chosen) throw new NativeActionError('INVALID_INPUT', "节点不存在");
  const connection = { profileId: profile.id, cancelled: false };
  proxyConnection = connection;
  const host = chosen.server;
  lockNetwork(profile.id, restoring ? '正在恢复上次代理连接' : '正在建立代理连接', true);
  try {
    if (state.settings.proxyKillSwitch !== false) atomicJson(lockFile(), { profileId: profile.id });
    configureResolver(state.settings.proxyDnsProtection !== false);
    await isolateNetwork();
    requireProxyConnection(connection);
    if (dnsCore) await stopDnsCore();
    await stopCore(true);
    requireProxyConnection(connection);
    if (!fs.existsSync(exe)) throw new NativeActionError('BRIDGE_UNAVAILABLE', '当前构建未包含 mihomo 内核；请运行 npm run cores 后重建。');
    const address = await publicLookup(host, strictResolver);
    requireProxyConnection(connection);
    [proxyPort, coreController] = await availableCorePorts(explicitProfile ? 0 : PROXY_PORT);
    requireProxyConnection(connection);
    const pinned = { ...chosen, server: address.address };
    if (!require("node:net").isIP(host)) {
      pinned.servername ??= host;
      pinned.sni ??= host;
    }
    const yaml = runtimeConfig(
      [pinned],
      proxyPort,
      coreController,
      crypto.randomBytes(24).toString("hex"),
      nodeName,
      proxyDns(dnsOverride ?? state.settings.dns, strictResolver),
    );
    activeProxyProfile = profile;
    activeProxyNode = nodeName;
    coreSecret = yaml.secret;
    const dir = dataPath("core");
    await fsp.mkdir(dir, { recursive: true, mode: 0o700 });
    requireProxyConnection(connection);
    coreCfgFile = path.join(dir, "runtime.yaml");
    atomicJson(path.join(dir, "profile-meta.json"), {
      activeProfile: profile.id,
      updated: Date.now(),
    });
    const yamlText = require("js-yaml").dump(yaml, {
      noRefs: true,
      lineWidth: 100,
    });
    await fsp.writeFile(coreCfgFile, yamlText, { mode: 0o600 });
    requireProxyConnection(connection);
    const { spawn } = require("node:child_process");
    const proc = coreProcess = spawn(
      exe,
      ["-d", dir, "-f", coreCfgFile, "-ext-ctl", `127.0.0.1:${coreController}`],
      {
        windowsHide: true,
        // Do not persist destination or error output from a shared browser proxy.
        stdio: "ignore",
      },
    );
    const lost = () => {
      if (coreProcess !== proc) return;
      coreProcess = null;
      if (state.proxy.enabled && shutdownPhase === 'running') {
        const cleanup = handleProxyLoss('内核已停止').then(() => stopCore(true))
          .catch(() => notify('网络隔离未完成，请退出浏览器后重试。', true));
        networkChange = cleanup;
        void cleanup.finally(() => { if (networkChange === cleanup) networkChange = null; });
      }
    };
    proc.once('error', lost);
    proc.once('exit', lost);
    await waitCore(15000, connection);
    requireProxyConnection(connection);
    await sendController("PUT", "/proxies/Mica", { name: nodeName });
    requireProxyConnection(connection);
    if (dnsOverride && !await verifyCoreDnsResolution(coreController, coreSecret))
      throw new Error('自定义 DNS 解析失败');
    await setBrowserProxy(localProxyConfig(proxyPort));
    requireProxyConnection(connection);
    await resetNetworkPools();
    const routes = await Promise.all([partition, privateGroup?.session].filter(Boolean).map(ses => routeMatches(ses, proxyPort)));
    requireProxyConnection(connection);
    if (!routes.every(Boolean) || coreProcess !== proc || proc.exitCode != null || shutdownPhase !== 'running')
      throw new NativeActionError('NETWORK_FAILED', '未能确认浏览器代理路由，已停止连接');
    atomicJson(proxyResumeFile(), { version: 1, enabled: true, profileId: profile.id, node: nodeName });
    state.proxy = {
      enabled: true,
      status: "浏览器专属代理已连接",
      coreAvailable: true,
      profileId: profile.id,
      node: nodeName,
    };
    profile.selected = state.proxy.node;
    state.tabs
      .filter((t) => t.view && validTabUrl(t.url) && t.error !== NETWORK_BLOCKED)
      .forEach((t) => {
        t.loading = true;
        t.view.webContents.reloadIgnoringCache();
      });
    emitSnapshot();
  } catch (error) {
    await stopCore(true);
    if (connection.cancelled) {
      lockNetwork(profile.id, '已取消连接，保持阻止直连');
      await isolateNetwork();
      throw new NativeActionError('STALE_DOCUMENT', '代理连接已取消');
    }
    await handleProxyLoss('代理连接失败');
    throw error;
  } finally {
    if (proxyConnection === connection) proxyConnection = null;
  }
}
async function stopCore(keepRoute = false) {
  // Explicit disconnect cancels reconnect intent even if releasing the route later fails.
  if (!keepRoute) atomicJson(proxyResumeFile(), { version: 1, enabled: false });
  const proc = coreProcess;
  if (!proc && !coreCfgFile && !networkBlocked() && !state.proxy.enabled) return;
  if (!keepRoute) {
    lockNetwork(state.proxy.profileId, '正在断开代理', true);
    try { await isolateNetwork(); }
    catch (error) { lockNetwork(state.proxy.profileId, '网络隔离失败'); throw error; }
  }
  coreProcess = null;
  if (proc) {
    try { proc.kill(); } catch {}
    await new Promise((resolve) => {
      if (proc.exitCode != null) return resolve();
      proc.once("exit", resolve);
      setTimeout(resolve, 2500);
    });
  }
  if (coreCfgFile) await fsp.rm(coreCfgFile, { force: true }).catch(() => {});
  coreCfgFile = "";
  coreSecret = "";
  if (keepRoute) return;
  try { await restoreSystemProxy('已断开，使用系统网络'); }
  catch (error) { lockNetwork(state.proxy.profileId, '恢复网络失败'); throw error; }
}
// A DNS-only mihomo instance in direct mode: no proxy node, no VPN/TUN, only
// custom upstream DNS resolution for the browser session and built-in fetches.
async function verifyCoreDnsResolution(controllerPort, secret) {
  for (const name of ["www.baidu.com", "www.qq.com"]) {
    try {
      const res = await fetch(
        `http://127.0.0.1:${controllerPort}/dns/query?name=${encodeURIComponent(name)}&type=A`,
        { headers: { Authorization: `Bearer ${secret}` }, signal: AbortSignal.timeout(8000) },
      );
      if (!res.ok) return false;
      const body = await res.json().catch(() => null);
      const answers = Array.isArray(body?.Answer) ? body.Answer : [];
      if (answers.some((a) => a && (a.type === 1 || a.type === 28 || require("node:net").isIP(String(a.data || ""))))) return true;
    } catch { return false; }
  }
  return false;
}
function makeCustomResolver(normalized) {
  const plain = plainDnsServers(normalized);
  if (!plain.length) return null;
  const resolver = new (require("node:dns").promises.Resolver)({ timeout: 2500, tries: 1 });
  resolver.setServers(plain);
  return resolver;
}
async function startDnsCore(servers) {
  if (dnsCore) await stopDnsCore();
  const exe = coreExecutable();
  if (!fs.existsSync(exe)) throw new Error("当前构建未包含 mihomo 内核；请运行 npm run cores 后重建");
  const [port, controller] = await availableCorePorts();
  const secret = crypto.randomBytes(24).toString("hex");
  const dir = dataPath("dns-core");
  await fsp.mkdir(dir, { recursive: true, mode: 0o700 });
  const cfgFile = path.join(dir, "runtime.yaml");
  const yaml = {
    "mixed-port": port,
    "allow-lan": false,
    "bind-address": "127.0.0.1",
    mode: "direct",
    "log-level": "silent",
    ipv6: false,
    "external-controller": `127.0.0.1:${controller}`,
    secret,
    "external-ui": "",
    "find-process-mode": "off",
    tun: { enable: false },
    dns: mihomoDns(servers),
    profile: { "store-selected": false, "store-fake-ip": false },
    proxies: [{ name: "DIRECT-DNS", type: "direct" }],
    "proxy-groups": [{ name: "Mica", type: "select", proxies: ["DIRECT-DNS"] }],
    rules: ["MATCH,DIRECT-DNS"],
  };
  await fsp.writeFile(cfgFile, require("js-yaml").dump(yaml, { noRefs: true }), { mode: 0o600 });
  const { spawn } = require("node:child_process");
  const proc = spawn(exe, ["-d", dir, "-f", cfgFile, "-ext-ctl", `127.0.0.1:${controller}`], {
    windowsHide: true, stdio: "ignore",
  });
  dnsCore = proc;
  dnsCorePort = port;
  dnsCoreController = controller;
  dnsCoreSecret = secret;
  dnsCoreCfg = cfgFile;
  const cleanupFailed = async () => {
    if (dnsCore === proc) dnsCore = null;
    try { proc.kill(); } catch {}
    await new Promise((resolve) => {
      if (proc.exitCode != null) return resolve();
      proc.once("exit", resolve);
      setTimeout(resolve, 2000);
    });
    await fsp.rm(cfgFile, { force: true }).catch(() => {});
    if (dnsCoreCfg === cfgFile) dnsCoreCfg = "";
    if (!coreProcess && !networkBlocked()) await setBrowserProxy({ mode: "system" }).catch(() => {});
  };
  let ready = false;
  for (let i = 0; i < 40; i++) {
    if (proc.exitCode != null || proc.signalCode != null) break;
    try {
      const res = await fetch(`http://127.0.0.1:${controller}/version`, {
        headers: { Authorization: `Bearer ${secret}` }, signal: AbortSignal.timeout(400),
      });
      if (res.ok) { ready = true; break; }
    } catch {}
    await new Promise((r) => setTimeout(r, 100));
  }
  if (!ready) {
    await cleanupFailed();
    throw new Error("自定义 DNS 内核启动失败，未切换网络");
  }
  // Verify the upstream actually resolves before routing browser traffic through it.
  if (!await verifyCoreDnsResolution(controller, secret)) {
    await cleanupFailed();
    throw new Error("自定义 DNS 服务器无法解析域名（当前网络可能屏蔽了 53 端口或该地址不可达），已保持原网络不变。建议改用加密 DNS：https://dns.alidns.com/dns-query 或 https://doh.pub/dns-query");
  }
  await setBrowserProxy(localProxyConfig(port));
  proc.once("exit", () => {
    if (dnsCore !== proc) return;
    dnsCore = null;
    dnsCoreCfg = "";
    if (!coreProcess && !networkBlocked() && shutdownPhase === "running") {
      dnsResolver = null;
      if (state.settings.dns) {
        state.settings.dns = "";
        saveBrowserState();
      }
      setBrowserProxy({ mode: "system" }).catch(() => {});
      notify("自定义 DNS 内核已退出，已自动恢复系统 DNS");
      emitSnapshot();
    }
  });
}
async function stopDnsCore() {
  const proc = dnsCore;
  dnsCore = null;
  dnsCorePort = 0; dnsCoreController = 0; dnsCoreSecret = "";
  if (proc) {
    try { proc.kill(); } catch {}
    await new Promise((resolve) => {
      if (proc.exitCode != null) return resolve();
      proc.once("exit", resolve);
      setTimeout(resolve, 2000);
    });
  }
  if (dnsCoreCfg) await fsp.rm(dnsCoreCfg, { force: true }).catch(() => {});
  dnsCoreCfg = "";
  if (!coreProcess && !networkBlocked()) await setBrowserProxy({ mode: "system" }).catch(() => {});
}
// Applies targetDns and returns the normalized applied value. On failure never leaves
// traffic pointing at an unverified DNS; throws an error carrying fallbackDns.
async function applyDnsSetting(targetDns = state.settings.dns) {
  const normalized = dnsServers(targetDns).join(",");
  const previousDns = state.settings.dns;
  if (coreProcess && activeProxyProfile) {
    const profile = activeProxyProfile, node = activeProxyNode;
    try {
      await startCore(profile, node, normalized);
      dnsResolver = makeCustomResolver(normalized);
      return normalized;
    } catch (cause) {
      let fallback = previousDns;
      try {
        await startCore(profile, node, previousDns);
        dnsResolver = makeCustomResolver(previousDns);
      } catch {
        try {
          await startCore(profile, node, "");
          dnsResolver = null;
          fallback = "";
        } catch {}
      }
      const wrapped = new Error(cause?.message || "自定义 DNS 应用失败，已恢复原网络");
      wrapped.fallbackDns = fallback;
      throw wrapped;
    }
  }
  await stopDnsCore();
  if (!normalized) {
    dnsResolver = null;
    return "";
  }
  try {
    await startDnsCore(normalized);
    dnsResolver = makeCustomResolver(normalized);
    return normalized;
  } catch (cause) {
    await stopDnsCore();
    dnsResolver = null;
    const wrapped = new Error(cause?.message || "自定义 DNS 启用失败，已回退系统 DNS");
    wrapped.fallbackDns = "";
    throw wrapped;
  }
}
async function sendController(method, route, body) {
  if (!coreProcess) throw new NativeActionError('NETWORK_FAILED', "代理内核尚未启动");
  const response = await fetch(`http://127.0.0.1:${coreController}${route}`, {
    method,
    redirect: 'error',
    headers: {
      Authorization: `Bearer ${coreSecret}`,
      "Content-Type": "application/json",
    },
    body: body ? JSON.stringify(body) : undefined,
    signal: AbortSignal.timeout(7000),
  });
  if (!response.ok) {
    response.body?.cancel().catch(() => {});
    throw new NativeActionError('NETWORK_FAILED', `本地节点设置失败（${response.status}）`);
  }
  return response.status === 204 ? null : response.json().catch(() => null);
}
function profileById(id) {
  const p = state.profiles.find((p) => p.id === id);
  if (!p) throw new NativeActionError('INVALID_INPUT', "订阅不存在");
  return p;
}
function createDownloadManager() {
  downloadManager = new DownloadManager({
    directory: app.getPath("downloads"),
    statePath: dataPath("downloads.json"),
    connections: () => state.settings.connections,
    fetcher: (url, options) =>
      partition.fetch(url, { ...options, redirect: "follow" }),
    // 下载进度与状态变化只推下载列表增量，不再重发包含收藏、历史与搜索词的整份快照。
    emit: () => {
      if (downloadManager) send({ type: "downloads", data: downloadManager.snapshot() });
    },
  });
  downloadManager.setRateLimit(state.settings.downloadLimit || 0);
}
async function addDownload(url, metadata = {}) {
  if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
  url = httpUrl(url);
  const headers = {};
  if (validTabUrl(metadata.referrer)) headers.Referer = metadata.referrer;
  if (typeof metadata.userAgent === "string" && metadata.userAgent.length < 512)
    headers["User-Agent"] = metadata.userAgent;
  const id = await downloadManager.add(url, { name: metadata.name, headers });
  emitSnapshot();
  return id;
}
function initializeState() {
  const record = (value) => value && typeof value === "object" && !Array.isArray(value) ? value : {};
  adFilter = loadJson(dataPath("adblock.json"), compileAdBlock(), compileAdBlock);
  normalZoom = new SiteZoom(loadJson(dataPath('site-zoom.json'), []));
  const saved = record(loadJson(dataPath("browser.json"), {}));
  const settings = record(saved.settings);
  let customTemplate = "";
  try {
    customTemplate = settings.searchTemplate
      ? searchTemplate(settings.searchTemplate)
      : "";
  } catch {
    customTemplate = "";
  }
  let sleepAllow = [];
  try { sleepAllow = autoSleepAllowList(settings.sleepAllow); } catch { sleepAllow = []; }
  state.settings = {
    ...DEFAULT_SETTINGS,
    ...settings,
    theme: ["light", "dark", "system"].includes(settings.theme)
      ? settings.theme
      : DEFAULT_SETTINGS.theme,
    connections: [2, 4, 8, 16].includes(settings.connections)
      ? settings.connections
      : 8,
    searchEngine:
      settings.searchEngine === "custom" && customTemplate
        ? "custom"
        : settings.searchEngine === "duckduckgo"
          ? "duckduckgo"
          : "bing",
    searchTemplate: customTemplate,
    downloadLimit: DOWNLOAD_LIMITS.includes(settings.downloadLimit)
      ? settings.downloadLimit
      : 0,
    dns: (() => { try { return dnsServers(settings.dns).join(","); } catch { return ""; } })(),
    proxyKillSwitch: settings.proxyKillSwitch !== false,
    proxyDnsProtection: settings.proxyDnsProtection !== false,
    restoreSession: settings.restoreSession !== false,
    developerMode: settings.developerMode === true,
    webDebugging: settings.webDebugging === true,
    autoSleep: settings.autoSleep === true,
    autoSleepMinutes: AUTO_SLEEP_MINUTES.includes(settings.autoSleepMinutes) ? settings.autoSleepMinutes : 30,
    sleepAllow,
    credentialHints: settings.credentialHints !== false,
    bookmarkBar: settings.bookmarkBar !== false,
  };
  state.bookmarks = Array.isArray(saved.bookmarks)
    ? saved.bookmarks
        .filter(x => x && typeof x.url === 'string' && validTabUrl(x.url) && typeof x.title === 'string' && Number.isFinite(x.time))
        .slice(0, 2000)
        .map(({url,title,time,folder}) => ({ url, title, time, ...(typeof folder === 'string' && folder.trim() && folder.length <= 40 ? {folder:folder.trim()} : {}) }))
    : [];
  state.history = browserHistory.normalizeVisits(loadJson(dataPath("history.json"), []))
    .filter(({url}) => validTabUrl(url))
    .map(({url,title,time,visits}) => ({ url, title: typeof title === 'string' ? title : hostLabel(url), time, visits }))
    .slice(0, browserHistory.MAX_HISTORY);
  state.searchQueries = browserHistory.normalizeQueries(loadJson(dataPath("search-queries.json"), []));
  passwordVault = new VaultStore({ safeStorage, file: dataPath("passwords.enc") });
  const vaultState = passwordVault.load();
  state.credentials = vaultState.items;
  state.credentialsLocked = vaultState.locked;
  translationSettings = new TranslationSettings(safeStorage, dataPath('translation.enc'));
  translationSettings.load();
  loadUserScripts();
  loadUserScriptValues();
  loadProfiles();
  createDownloadManager();
}
async function initializeTabs() {
  const restored = parseSession(state.settings.restoreSession
    ? loadJson(dataPath("session.json"), null) : null);
  state.tabs = restored.tabs.map((item) => ({ ...item, loading: false, visible: false, view: null, restored: item.url !== "mica://newtab", lastActiveAt: Date.now() }));
  if (!state.tabs.length) {
    await newTab();
    return;
  }
  state.activeId = restored.activeId;
  state.tabs.forEach((tab) => { tab.visible = tab.id === state.activeId; });
  const selected = activeTab();
  if (selected?.url !== "mica://newtab") {
    // Preserve the saved title until the site actually supplies a new one.
    selected.restored = false;
    void navigateTab(selected, selected.url);
  }
  positionViews();
  saveSessionState();
}
function createWindow() {
  const appearance = resolvedAppearance();
  mainWindow = new BrowserWindow({
    width: 1430,
    height: 960,
    // A 960 px snapped frame at 150% leaves slightly less than 640 DIP inside the Win32 borders.
    minWidth: process.platform === "win32" ? 632 : 760,
    minHeight: 560,
    show: false,
    backgroundColor: appearance === "dark" ? "#202630" : "#e8ecf2",
    title: "Mica · 让浏览，轻一点",
    titleBarStyle: "hidden",
    frame: false,
    backgroundMaterial: process.platform === "win32" ? "mica" : undefined,
    vibrancy: process.platform === "darwin" ? "sidebar" : undefined,
    visualEffectState: "active",
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      devTools: false,
      nodeIntegration: false,
      contextIsolation: true,
      sandbox: true,
      webSecurity: true,
      allowRunningInsecureContent: false,
    },
  });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (validExternal(url)) requestNewTab(url);
    return { action: "deny" };
  });
  mainWindow.webContents.on("will-navigate", (event) => event.preventDefault());
  mainWindow.webContents.on("will-redirect", (event) => event.preventDefault());
  mainWindow.webContents.on("will-attach-webview", (event) =>
    event.preventDefault(),
  );
  mainWindow.webContents.session.setPermissionRequestHandler(
    (_wc, _permission, callback) => callback(false),
  );
  mainWindow.webContents.on("before-input-event", (event, input) => {
    if (input.type !== "keyDown") return;
    if (input.key === 'Escape' && pageFullscreen.exit()) { event.preventDefault(); return; }
    if (developerShortcut(event, input) || pageShortcut(event, input)) return;
    if ((input.control || input.meta) && input.key === "j") {
      event.preventDefault();
      send({ type: "ui", command: "downloads" });
    }
    if ((input.control || input.meta) && input.key === "d") {
      event.preventDefault();
      if (activeTab()?.isPrivate) notify("无痕页不保存收藏");
      else void addBookmark().catch(error => notify(error.message));
    }
  });
  const owner = mainWindow;
  owner.webContents.on('did-finish-load', () => {
    if (mainWindow !== owner || owner.isDestroyed() || shutdownPhase !== 'running') return;
    resetSnapshotDeltas();
    emitSnapshot();
  });
  let showFallback = setTimeout(() => {
    if (!owner.isDestroyed() && shutdownPhase === "running") owner.show();
  }, 6000);
  owner.once("ready-to-show", () => {
    clearTimeout(showFallback);
    if (shutdownPhase !== "running" || owner.isDestroyed()) return;
    owner.show();
    if (focusWhenReady) focusExistingWindow();
  });
  owner.webContents.on("will-prevent-unload", (event) => event.preventDefault());
  owner.on("resize", positionViews);
  owner.on('leave-full-screen', () => pageFullscreen.exit());
  owner.on('minimize', () => pageFullscreen.exit());
  owner.on('blur', () => credentialSubmissions.clear());
  owner.on('hide', () => { credentialSubmissions.clear(); pageFullscreen.exit(); });
  owner.on("close", () => {
    pageFullscreen.exit();
    saveSessionState();
    clearTimeout(historyWriteTimer);
    atomicJson(dataPath("history.json"), state.history);
    atomicJson(dataPath("search-queries.json"), state.searchQueries);
  });
  owner.on("closed", () => {
    clearTimeout(showFallback);
    externalLinksReady = false;
    closedTabs = [];
    pageFind.stop(activeTab());
    for (const tab of state.tabs) {
      try {
        if (tab.view && !tab.view.webContents.isDestroyed()) {
          tab.view.webContents.closeDevTools();
          tab.view.webContents.close({ waitForBeforeUnload: false });
        }
      } catch {}
    }
    state.tabs = [];
    retirePrivateGroup();
    windowViews.clear();
    if (mainWindow === owner) mainWindow = null;
  });
  const loadFailed = () => {
    clearTimeout(showFallback);
    console.error("MICA_UI_LOAD_FAILED");
    if (!owner.isDestroyed()) owner.destroy();
    app.quit();
  };
  if (isDev) owner.loadURL(`http://127.0.0.1:${PORT}`).catch(loadFailed);
  else owner.loadFile(path.join(app.getAppPath(), "dist/index.html")).catch(loadFailed);
}
async function addBookmark(payload = {}) {
  const tab = activeTab();
  if (tab?.isPrivate) throw new Error("无痕页不保存收藏");
  const url = payload.url || tab?.url;
  if (typeof url !== "string" || !validTabUrl(url)) throw new Error("当前页面不支持收藏");
  const index = state.bookmarks.findIndex((x) => x.url === url);
  if (index >= 0) {
    replaceBookmarks(state.bookmarks.filter(b => b.url !== url));
    return false;
  }
  if (state.bookmarks.length >= 2000)
    throw new Error("收藏已满，请先清理一些项目");
  const title = typeof payload.title === "string" && payload.title.trim()
    ? payload.title.trim().slice(0, 160)
    : tab?.url === url ? tab.title : hostLabel(url);
  replaceBookmarks([{ title, url, time: Date.now() }, ...state.bookmarks]);
  return true;
}
async function downloadFromPage() {
  const tab = activeTab();
  if (!tab?.view) throw new Error("请先打开网页");
  const result = await dialog.showSaveDialog(mainWindow, {
    title: "保存下载文件",
    defaultPath: app.getPath("downloads"),
  });
  if (result.canceled || !result.filePath) return null;
  return result.filePath;
}
async function getUpdate() {
  if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
  const current = app.getVersion();
  const response = await partition.fetch(
    "https://api.github.com/repos/smcloudcat/mica/releases/latest",
    {
      headers: {
        Accept: "application/vnd.github+json",
        "X-GitHub-Api-Version": "2022-11-28",
        "User-Agent": `Mica/${current}`,
      },
      credentials: 'omit', redirect: 'error', cache: 'no-store', signal: AbortSignal.timeout(15000),
    },
  );
  if (response.status === 404)
    return {
      available: false,
      channel: "stable",
      message: "目前还没有公开的正式版本；预览草稿不会出现在稳定更新通道。",
      url: "https://github.com/smcloudcat/mica/releases/",
    };
  if (!response.ok)
    throw new Error(`GitHub 请求失败（HTTP ${response.status}），请稍后再试。`);
  const bytes = await readBodyLimited(response, 1024 * 1024);
  return parseReleaseUpdate(JSON.parse(bytes.toString("utf8")), current);
}
// 0.8.1：备份导出整理、口令派生与导入解密校验都移到独立线程，主进程只选文件并收结果。
function runBackupWorker(workerData) {
  return new Promise((resolve, reject) => {
    const worker = new Worker(path.join(__dirname, "backup-worker.cjs"), { workerData });
    let settled = false;
    const finish = (fn, value) => {
      if (settled) return;
      settled = true;
      clearTimeout(timer);
      worker.terminate().catch(() => {});
      fn(value);
    };
    const timer = setTimeout(() => finish(reject, new NativeActionError('TIMEOUT', '备份处理超时，请重试')), 120000);
    worker.once("message", (message) => {
      if (message && message.ok) finish(resolve, message);
      else finish(reject, decodeActionError(message?.error));
    });
    worker.once("error", (error) => finish(reject, new Error("备份处理失败：" + (error?.message || "未知错误"))));
    worker.once("exit", (code) => { if (!settled && code !== 0) finish(reject, new Error("备份处理失败")); });
  });
}
const buildBackupInWorker = (input, categories, encrypted, passphrase) =>
  runBackupWorker({ op: "export", input, categories, encrypted, passphrase });
const parseBackupInWorker = async (raw, passphrase) =>
  (await runBackupWorker({ op: "parse", raw, passphrase })).preview;
// Dry-run merge against current local data for the restore "预览差异" step.
function backupDiff(data) {
  const plan = backupFormat.mergeBackup({
    bookmarks: state.bookmarks, history: state.history, searchQueries: state.searchQueries,
    credentials: state.credentials, scripts: userScripts,
  }, data, backupFormat.CATEGORIES);
  return {
    added: plan.added, duplicates: plan.duplicates, capacity: plan.capacity,
    settings: Object.keys(plan.settings || {}).length, startSettings: plan.startSettings ? 1 : 0,
  };
}
async function dispatch(action, payload = {}) {
  if (action === 'cancelProxyConnection') return cancelProxyConnection();
  // Settings may restart the core. Reject overlapping changes rather than let
  // an old disconnect or DNS rollback unpin a newer connection.
  if (['connectProxy', 'selectNode', 'disconnectProxy', 'removeProfile', 'settings'].includes(action)) {
    if (networkChange) throw new NativeActionError('NETWORK_BLOCKED', '网络配置正在切换，请稍后再试');
    const change = dispatchAction(action, payload);
    networkChange = change;
    try { return await change; }
    finally { if (networkChange === change) networkChange = null; }
  }
  return dispatchAction(action, payload);
}
async function dispatchAction(action, payload) {
  if (!payload || typeof payload !== "object" || Array.isArray(payload))
    payload = {};
  if (action === "viewport" && (shutdownPhase !== "running" || payload.tabId !== state.activeId ||
      payload.viewportRevision !== viewportRevision)) return null;
  // React unmount cleanup often arrives after switchTab or navigation already
  // ended the find session. A stale cleanup is a no-op, never a new command.
  if (action === 'stopFind') {
    const tab = activeTab();
    if (tab && tab.id === payload.tabId && viewportRevision === payload.viewportRevision &&
        (tab.documentRevision ?? 0) === payload.documentRevision && tab.url === payload.expectedUrl &&
        typeof payload.token === 'string') pageFind.stop(tab, payload.token);
    return null;
  }
  if (Object.hasOwn(payload, "tabId") && payload.tabId !== state.activeId)
    throw new NativeActionError('STALE_DOCUMENT', "标签页已切换，请重新操作");
  if (activeTab()?.isPrivate && ["bookmark", "removeBookmark", "removeBookmarks", "moveBookmarks", "editBookmark", "pickBookmarkFile", "importBookmarks", "importChromeBookmarks", "exportBookmarks", "removeHistory", "clearHistory", "removeSearchQuery", "removeSearchQueries", "clearSearchQueries", "saveCredential", "removeCredential", "importCredentialCsv", "exportBackup", "pickBackupFile", "previewBackup", "applyBackup", "cancelBackup", "download", "setAdBlock"].includes(action))
    throw new Error("无痕页不能修改收藏、历史、下载或过滤规则，请切换到普通标签页");
  switch (action) {
    case "snapshot":
      // A newly mounted listener may have missed an earlier load-time push.
      resetSnapshotDeltas();
      return snapshot();
    case 'showMoreMenu': {
      const tab = activeTab(), revision = viewportRevision;
      if (Object.hasOwn(payload, 'bookmarkRevision')) library.checkRevision(payload.bookmarkRevision, state.bookmarkRevision);
      return require('./more-menu.cjs').popup(Menu, mainWindow, payload,
        () => shutdownPhase === 'running' && activeTab() === tab && payload.tabId === tab?.id &&
          (!Object.hasOwn(payload, 'bookmarkRevision') || payload.bookmarkRevision === state.bookmarkRevision) &&
          payload.viewportRevision === revision && viewportRevision === revision);
    }
    case 'translationSettings': {
      if (!translationSettings) throw new Error('翻译配置尚未就绪');
      if (payload.operation === 'get') return translationSettings.public();
      if (activeTab()?.isPrivate) throw new Error('请切换到普通标签页后配置翻译');
      if (payload.operation === 'save') {
        const value = translationSettings.save(payload.settings);
        translations.cancelAll();
        return value;
      }
      if (payload.operation !== 'test') throw new Error('翻译配置操作无效');
      if (networkBlocked()) throw new NativeActionError('NETWORK_BLOCKED', NETWORK_BLOCKED);
      const service = translationSettings.value, route = proxyConfig, started = Date.now();
      try {
        const text = await requestTranslation(partition, 'Hello world.', 'zh-CN', AbortSignal.timeout(service.provider === 'ai' ? 60000 : 20000), service);
        if (translationSettings.value !== service || proxyConfig !== route || networkBlocked()) throw new Error();
        return { ok: !!text, elapsedMs: Date.now() - started };
      } catch (error) {
        if (networkBlocked() || proxyConfig !== route) throw new NativeActionError('NETWORK_BLOCKED', NETWORK_BLOCKED);
        if (translationSettings.value !== service) throw new NativeActionError('STALE_DOCUMENT', '翻译配置已更新');
        const encoded = encodeActionError(error);
        throw new NativeActionError(encoded.code === 'OPERATION_FAILED' ? 'NETWORK_FAILED' : encoded.code, '连接测试失败，请检查接口地址、密钥、模型、额度或网络。测试未使用网页正文。');
      }
    }
    case 'credentialSubmission': {
      const tab = activeTab(), wc = currentPage(tab, viewportRevision, payload);
      if (tab.isPrivate || state.credentialsLocked || state.settings.credentialHints === false) { credentialSubmissions.clear(tab); return null; }
      const valid = () => {
        try { return activeTab() === tab && currentPage(tab, viewportRevision, payload) === wc; } catch { return false; }
      };
      if (payload.operation === 'dismiss') { credentialSubmissions.clear(tab); return null; }
      if (payload.operation === 'confirm') {
        library.checkRevision(payload.revision, state.credentialRevision);
        const draft = credentialSubmissions.confirm(tab, payload.id, state.credentials);
        const next = credentialStoreLib.upsertCredential(state.credentials, draft);
        state.credentials = persistCredentials(next); state.credentialRevision++;
        credentialSubmissions.clear(tab); emitSnapshot(); return { saved: true };
      }
      if (payload.operation !== 'status') throw new Error('密码提示操作无效');
      if (!credentialSubmissions.get(tab)) return null;
      checkCredentialPage(tab, true);
      const hint = await runCredentialForm(tab, wc, valid, 'hint', false);
      const failed = await wc.executeJavaScriptInIsolatedWorld(618, [{ code: `Array.from(document.querySelectorAll('[role="alert"],[aria-invalid="true"],.error,.invalid-feedback')).slice(0,100).some(el=>el.getBoundingClientRect().width>0&&getComputedStyle(el).visibility==='visible'&&(el.getAttribute('aria-invalid')==='true'||!!el.textContent.trim()))` }]);
      if (!valid()) return null;
      return credentialSubmissions.status(tab, state.credentials, !!hint, failed === true);
    }
    case "checkNetworkPrivacy":
      return checkNetworkPrivacy();
    case "setAdBlock": {
      const next = compileAdBlock(payload);
      atomicJson(dataPath("adblock.json"), next.settings);
      adFilter = next;
      emitSnapshot();
      return { ...next.settings, builtIn: next.builtIn };
    }
    case "pausePrivateSite": {
      const tab = activeTab();
      const site = tab?.isPrivate && validTabUrl(tab.url) ? domain(new URL(tab.url).hostname) : "";
      if (!site || payload.host !== site || typeof payload.paused !== "boolean") throw new Error("当前网站已变化，请重新操作");
      tab.pausedHost = payload.paused ? site : "";
      emitSnapshot();
      return null;
    }
    case "closePrivateTabs":
      return closeTab(null, true);
    case "viewport": {
      const tab = activeTab();
      if (!tab || !tab.view) return null;
      const x = clamp(payload.x, 0, 10000),
        y = clamp(payload.y, 0, 10000),
        width = clamp(payload.width, 0, 10000),
        height = clamp(payload.height, 0, 10000);
      if (payload.visible === true && width > 0 && height > 0) {
        tab.bounds = { x, y, width, height };
        tab.visible = true;
      } else { tab.visible = false; pageFullscreen.exit(tab); }
      positionViews();
      return null;
    }
    case "newTab":
      if (Object.hasOwn(payload, "isPrivate") && typeof payload.isPrivate !== "boolean") throw new Error("无痕标记无效");
      return newTab(undefined, payload.isPrivate ?? !!activeTab()?.isPrivate);
    case "moveTab":
    case "setTabPinned":
      return arrangeTabs(action, payload);
    case "reopenTab":
      if (payload.tabId !== state.activeId) throw new Error('标签页已变化');
      return reopenTab();
    case 'pickWallpaper': {
      const tab = activeTab(), revision = viewportRevision;
      const valid = () => tab && tab.id === payload.tabId && activeTab() === tab && revision === viewportRevision &&
        !tab.isPrivate && tab.url === 'mica://newtab' && shutdownPhase === 'running';
      if (!valid()) throw new Error('请在普通起始页选择壁纸');
      return pickWallpaper(dialog, mainWindow, nativeImage, valid);
    }
    case 'sleepTab': {
      if (payload.viewportRevision !== viewportRevision || activeTab()?.isPrivate) throw new Error('当前页面已变化或为无痕页');
      const tab = state.tabs.find(t=>t.id===payload.id);
      try { await flushUserScriptTab(tab); } catch {}
      await sleepTab(tab,payload,()=>viewportRevision===payload.viewportRevision && shutdownPhase==='running' ? activeTab() : null,disposeTabView);
      positionViews();
      saveSessionState(); emitSnapshot(); return true;
    }
    case 'videoControl':
    case 'savePage':
    case 'copyScreenshot':
    case 'credentialHint':
    case 'fillCredential':
    case 'captureCredential':
    case 'searchSelection':
    case 'readArticle':
    case 'setSiteMedia':
    case 'clearSiteData':
    case 'translatePage': {
      const tab = activeTab();
      const wc = currentPage(tab, viewportRevision, payload);
      if (tab.isPrivate) throw new Error('无痕浏览不提供此项操作');
      const isCurrent = () => {
        try {
          return shutdownPhase === 'running' && activeTab() === tab && currentPage(tab, viewportRevision, payload) === wc;
        } catch { return false; }
      };
      if (action === 'videoControl') return videoControl(wc, payload, isCurrent);
      if (action === 'credentialHint') {
        const hint = await runCredentialForm(tab, wc, isCurrent, 'hint', true);
        return hint?.kind === 'register' || hint?.kind === 'login' ? hint.kind : null;
      }
      if (action === 'fillCredential') {
        const row = state.credentials.find(item => item.id === payload.id);
        if (!row || state.credentialsLocked) throw new Error('密码记录不可用');
        const filled = await runCredentialForm(tab, wc, isCurrent, 'fill', payload.focused === true, row);
        return { filledUser: !!filled?.filledUser, filledPassword: !!filled?.filledPassword, hasPasswordField: !!filled?.hasPasswordField, label: row.label };
      }
      if (action === 'captureCredential') {
        const captured = await runCredentialForm(tab, wc, isCurrent, 'capture', payload.focused === true);
        if (!captured) throw new Error('请在当前网站的登录或注册表单中操作');
        if (captured.mismatch) throw new Error('两次输入的密码不一致');
        const { username, password } = captured;
        if (typeof username !== 'string' || typeof password !== 'string' || username.length > 200 || password.length > 512)
          throw new Error('账号或密码过长，未读取');
        return { url: new URL(tab.url).origin + '/', label: hostLabel(tab.url), username, password };
      }
      if (action === 'savePage') {
        if (payload.viewport !== undefined && typeof payload.viewport !== 'boolean') throw new Error('截图模式无效');
        if (payload.viewport === true && payload.format !== 'png') throw new Error('网页或格式无效');
        return require('./page-save.cjs').savePage(wc,mainWindow,dialog,payload.format,isCurrent,() => attachViewForCapture(tab),{viewport:payload.viewport === true});
      }
      if (action === 'copyScreenshot') {
        if (payload.viewport !== true) throw new Error('截图模式无效');
        const data = await require('./page-save.cjs').copyScreenshot(wc, isCurrent, () => attachViewForCapture(tab));
        clipboard.writeImage(nativeImage.createFromBuffer(data));
        return true;
      }
      if (action === 'searchSelection') {
        const raw = await wc.executeJavaScriptInIsolatedWorld(617, [{ code: '(window.getSelection && window.getSelection().toString()) || ""' }]);
        if (!isCurrent()) throw new Error('网页已变化，请重试');
        const query = selectionQuery(typeof raw === 'string' ? raw : '');
        const url = selectionSearchUrl(query, state.settings.searchEngine, state.settings.searchTemplate);
        if (!url) throw new Error('请先在网页中选中文字');
        recordSearchQueries(query, false);
        const id = await newTab(undefined, false);
        const next = state.tabs.find(item => item.id === id);
        if (next && next.url === 'mica://newtab') void navigateTab(next, url).catch(() => notify('无法打开搜索页面'));
        send({type:'ui', command:'showTab'});
        return id;
      }
      if (action === 'readArticle') return readArticle(wc, isCurrent);
      if (action === 'setSiteMedia') return sites.set(tab, payload.mode);
      if (action === 'clearSiteData') return sites.clear(tab, partition, isCurrent);
      if (payload.operation === 'status') return translations.status(tab);
      if (payload.operation === 'cancel') { translations.cancel(tab); return translations.status(tab); }
      if (payload.operation === 'restore') return translations.restore(tab, wc, isCurrent);
      if (payload.operation !== 'start') throw new Error('翻译操作无效');
      translationOptions(tab.url, payload);
      if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
      if (!translationSettings || translationSettings.locked) throw new Error('翻译配置不可用');
      const service = translationSettings.value;
      if (payload.automatic === true && !service.autoTranslate) throw new Error('自动翻译已关闭');
      const translationRoute = proxyConfig;
      return translations.start(tab, wc, payload, () => isCurrent() && proxyConfig === translationRoute &&
        translationSettings.value === service && !networkBlocked(), service);
    }
    case "findInPage":
    case "setSiteZoom":
    case "copyLink": {
      const tab = activeTab();
      const wc = currentPage(tab, viewportRevision, payload);
      if (action === 'findInPage') pageFind.search(tab, wc, payload);
      else if (action === 'setSiteZoom') changeZoom(tab, payload.zoom);
      else {
        if (tab.isPrivate) throw new Error('无痕页不支持分享');
        clipboard.writeText(wc.getURL());
      }
      return null;
    }
    case "switchTab": {
      if (Object.hasOwn(payload,'expectedUrl')) {
        const target = state.tabs.find(t => t.id === payload.id);
        if (!target || target.isPrivate || activeTab()?.isPrivate || payload.expectedUrl !== target.url)
          throw new Error("目标标签页已变化，请重试");
      }
      return switchTab(String(payload.id || ""));
    }
    case "closeTab":
      return closeTab(String(payload.id || ""));
    case "closeTabs": {
      if (activeTab()?.isPrivate) throw new Error("无痕页不支持批量关闭");
      const mode = String(payload.mode || "");
      if (!["others", "right", "sleeping"].includes(mode)) throw new Error("不支持的批量关闭操作");
      const target = mode === "sleeping" ? null : state.tabs.find(t => t.id === String(payload.id || ""));
      if (mode !== "sleeping" && !target) throw new Error("标签页不存在");
      if (target?.isPrivate) throw new Error("无痕页不支持批量关闭");
      let ids;
      if (mode === "sleeping") ids = state.tabs.filter(t => !t.isPrivate && t.restored && t.url !== "mica://newtab").map(t => t.id);
      else if (mode === "others") ids = state.tabs.filter(t => t.id !== target.id && !t.isPrivate).map(t => t.id);
      else {
        const index = state.tabs.indexOf(target);
        ids = state.tabs.slice(index + 1).filter(t => !t.isPrivate).map(t => t.id);
      }
      for (const id of ids) closeTab(id);
      return ids.length;
    }
    case "copyTabLink": {
      const tab = state.tabs.find(t => t.id === String(payload.id || ""));
      if (!tab) throw new Error("标签页不存在");
      if (tab.isPrivate) throw new Error("无痕页不支持复制链接");
      clipboard.writeText(tab.url);
      return null;
    }
    case "setTabMuted": {
      const tab = state.tabs.find(t => t.id === String(payload.id || ""));
      if (!tab || typeof payload.muted !== "boolean") throw new Error("标签页不存在");
      if (tab.isPrivate) throw new Error("无痕页不支持静音控制");
      const wc = tab.view?.webContents;
      if (!wc) throw new Error("标签页尚未加载");
      wc.setAudioMuted(payload.muted);
      emitSnapshot();
      return null;
    }
    case "navigate":
      return navigateTab(activeTab(), String(payload.input || ""));
    case "back":
    case "forward":
    case "reload":
      if (action === "reload" && payload.stop === true) {
        const tab = activeTab();
        if (tab?.loading && tab.id === payload.tabId && tab.url !== "mica://newtab" &&
            (!Object.hasOwn(payload, "expectedUrl") || payload.expectedUrl === tab.url))
          tab.view?.webContents.stop();
        return null;
      }
      return navigation(action);
    case "bookmark":
      return addBookmark(payload);
    case "removeBookmark": {
      if (Object.hasOwn(payload, "revision")) library.checkRevision(payload.revision, state.bookmarkRevision);
      const next = state.bookmarks.filter(b => b.url !== (payload.url || activeTab()?.url));
      if (next.length === state.bookmarks.length) return false;
      replaceBookmarks(next);
      return true;
    }
    case "editBookmark":
    case "importBookmarks":
      library.checkRevision(payload.revision, state.bookmarkRevision);
      replaceBookmarks(action === "editBookmark" ? library.edit(state.bookmarks, payload) : library.merge(state.bookmarks, payload.records));
      return null;
    case "removeBookmarks":
    case "moveBookmarks": {
      library.checkRevision(payload.revision, state.bookmarkRevision);
      if (state.isPrivate || activeTab()?.isPrivate) throw new Error("无痕浏览不修改收藏");
      const urls = Array.isArray(payload.urls) ? payload.urls : [];
      const next = action === "removeBookmarks"
        ? library.removeByUrls(state.bookmarks, urls)
        : library.moveByUrls(state.bookmarks, urls, payload.folder);
      replaceBookmarks(next);
      return next.length;
    }
    case "pickBookmarkFile":
    case "exportBookmarks": {
      library.checkRevision(payload.revision, state.bookmarkRevision);
      const tab = activeTab();
      const document = tab?.documentRevision, url = tab?.url;
      const unchanged = () => shutdownPhase === "running" && !!tab && activeTab() === tab && !tab.isPrivate &&
        tab.documentRevision === document && tab.url === url && state.bookmarkRevision === payload.revision;
      if (action === "exportBookmarks") return library.save(dialog, mainWindow, state.bookmarks, unchanged);
      const text = await library.pick(dialog, mainWindow);
      if (!unchanged()) throw new NativeActionError('STALE_DOCUMENT', "标签页或收藏已变化，请重新选择");
      return text;
    }
    case "importChromeBookmarks": {
      library.checkRevision(payload.revision, state.bookmarkRevision);
      if (state.isPrivate || activeTab()?.isPrivate) throw new Error("无痕浏览不导入收藏");
      const tab = activeTab(), document = tab?.documentRevision, url = tab?.url;
      const unchanged = () => {
        if (shutdownPhase !== 'running' || !tab || activeTab() !== tab || tab.isPrivate || tab.documentRevision !== document || tab.url !== url)
          throw new NativeActionError('STALE_DOCUMENT', '页面已变化，请重新导入');
        library.checkRevision(payload.revision, state.bookmarkRevision);
      };
      const found = await library.readChromeBookmarks(app.getPath("localAppData"));
      unchanged();
      if (!found) throw new Error("未在本机找到可导入的 Chrome／Edge 书签");
      const existing = new Set(state.bookmarks.map((b) => new URL(b.url).href));
      const additions = found.records.filter((row) => !existing.has(row.url));
      const duplicate = found.records.length - additions.length;
      const { response } = await dialog.showMessageBox(mainWindow, {
        type: "question",
        title: "从 Chrome／Edge 导入书签",
        message: `从本机 ${found.name}（${found.profile}）导入书签？`,
        detail: [
          `可导入 ${additions.length} 条新收藏，跳过重复 ${duplicate} 条、无效 ${found.invalid} 条；合计最多 2,000 条。`,
          "仅读取书签文件，不修改或删除 Chrome／Edge 的任何数据；导入后可随时在收藏面板编辑或删除。",
        ].join("\n"),
        buttons: ["取消", "确认导入"],
        defaultId: 0,
        cancelId: 0,
        noLink: true,
      });
      if (response !== 1) return null;
      unchanged();
      if (!additions.length) return { added: 0, duplicate, invalid: found.invalid, source: found.name };
      replaceBookmarks(library.merge(state.bookmarks, additions));
      emitSnapshot();
      notify(`已从 ${found.name} 导入 ${additions.length} 条收藏。`);
      return { added: additions.length, duplicate, invalid: found.invalid, source: found.name };
    }
    case "removeHistory":
    case "clearHistory":
      library.checkRevision(payload.revision, state.historyRevision);
      replaceHistory(action === "clearHistory" ? [] : library.removeRows(state.history, payload.indices), action === "clearHistory");
      return null;
    case "removeSearchQuery":
    case "removeSearchQueries":
    case "clearSearchQueries":
      library.checkRevision(payload.revision, state.searchQueryRevision);
      replaceSearchQueries(action === "clearSearchQueries"
        ? []
        : library.removeRows(state.searchQueries, action === "removeSearchQuery" ? [payload.index] : payload.indices, '搜索记录'));
      return null;
    case "importCredentialCsv": {
      library.checkRevision(payload.revision, state.credentialRevision);
      if (state.credentialsLocked) throw new NativeActionError('VAULT_LOCKED', '密码本已锁定，未导入任何记录');
      const tab = activeTab();
      const document = tab?.documentRevision;
      const url = tab?.url;
      const started = Date.now();
      return credentialCsvImport.run({ dialog, window: mainWindow, current: state.credentials,
        unchanged: () => shutdownPhase === 'running' && !!tab && activeTab() === tab && !tab.isPrivate &&
          tab.documentRevision === document && tab.url === url &&
          !state.credentialsLocked && state.credentialRevision === payload.revision && Date.now() - started < 300000,
        commit: next => { state.credentials = persistCredentials(next); state.credentialRevision++; emitSnapshot(); } });
    }
    case "saveCredential": {
      library.checkRevision(payload.revision, state.credentialRevision);
      if (payload.focused === true) {
        const tab = activeTab();
        currentPage(tab, viewportRevision, payload);
        checkCredentialPage(tab, true, payload.credential?.url);
        if (payload.credential?.id) {
          const previous = state.credentials.find(item => item.id === payload.credential.id);
          if (!previous || previous.username !== payload.credential.username) throw new Error('账号已变化，请重试');
          checkCredentialPage(tab, true, previous.url);
        }
      }
      const next = credentialStoreLib.upsertCredential(state.credentials, payload.credential);
      const rows = persistCredentials(next);
      state.credentials = rows;
      state.credentialRevision++;
      emitSnapshot();
      const id = payload.credential?.id ?? rows[0]?.id;
      return { id };
    }
    case "removeCredential": {
      library.checkRevision(payload.revision, state.credentialRevision);
      const next = credentialStoreLib.removeCredentialById(state.credentials, payload.id);
      const rows = persistCredentials(next);
      state.credentials = rows;
      state.credentialRevision++;
      emitSnapshot();
      return null;
    }
    case 'copyDiagnostics': {
      await clipboard.writeText(diagnosticText({ platform: 'windows', version: softwareVersion(), build: buildInfo(), runtime: runtimeInfo() }));
      return { copied: true };
    }
    case "copyCredential": {
      if (activeTab()?.isPrivate) throw new Error('无痕浏览不提供此项操作');
      const row = state.credentials.find(item => item.id === payload.id);
      if (!row || state.credentialsLocked) throw new Error("密码记录不可用");
      clipboard.writeText(row.password);
      return { label: row.label };
    }
    case "exportBackup": {
      const encrypted = payload.encrypted === true;
      if (encrypted && state.credentialsLocked) throw new NativeActionError('VAULT_LOCKED', "密码本已锁定，无法导出完整备份；可先导出不含密码的普通备份");
      const passphrase = encrypted ? backupFormat.checkPassphrase(payload.passphrase) : undefined;
      if (Array.isArray(payload.categories) && !payload.categories.some(key => backupFormat.CATEGORIES.includes(key)))
        throw new Error("请至少选择一类要导出的数据");
      const input = {
        version: app.getVersion(), exported: Date.now(),
        bookmarks: state.bookmarks, history: state.history, searchQueries: state.searchQueries,
        credentials: state.credentialsLocked ? [] : state.credentials,
        scripts: userScripts.map(scriptRecord),
        settings: state.settings, startSettings: payload.startSettings,
      };
      const { text, counts } = await buildBackupInWorker(input, payload.categories, encrypted, passphrase);
      const dest = await backupIO.save(dialog, mainWindow, encrypted);
      if (!dest) return null;
      const file = await backupIO.writeAsync(dest, text);
      return { ...file, encrypted, counts };
    }
    case "pickBackupFile": {
      const raw = await backupIO.pick(dialog, mainWindow);
      if (!raw) return null;
      const token = backupIO.stash(raw);
      let head;
      try { head = JSON.parse(raw); } catch { backupIO.clear(); throw new Error("备份文件不是有效的 JSON"); }
      if (head?.format === backupFormat.ENCRYPTED_FORMAT) return { token, encrypted: true, needsPassphrase: true };
      try {
        const preview = await parseBackupInWorker(raw);
        return { token, encrypted: false, needsPassphrase: false, exported: preview.exported,
          version: preview.data.version || '', counts: preview.counts, diff: backupDiff(preview.data) };
      } catch (error) { backupIO.clear(); throw error; }
    }
    case "previewBackup": {
      const raw = backupIO.take(payload.token, false);
      const preview = await parseBackupInWorker(raw, payload.passphrase);
      return { token: payload.token, encrypted: preview.encrypted, exported: preview.exported,
        version: preview.data.version || '', counts: preview.counts, diff: backupDiff(preview.data) };
    }
    case "applyBackup": {
      const raw = backupIO.take(payload.token, true);
      const preview = await parseBackupInWorker(raw, payload.passphrase);
      const categories = Array.isArray(payload.categories) ? payload.categories : [];
      const errors = {};
      // Check each new script offline before reserving space. Parsed local scripts
      // carry URL lists in requires, and the verified dependency bodies in requireData.
      let oversized = 0, invalidScripts = 0;
      if (categories.includes("scripts") && preview.counts.scripts) {
        const existing = new Set(userScripts.map(row => row.id));
        let bytes = Buffer.byteLength(JSON.stringify(userScripts.map(scriptRecord)));
        let count = userScripts.length;
        preview.data.scripts = preview.data.scripts.filter(row => {
          if (existing.has(row.id) || count >= MAX_USER_SCRIPTS) return true; // counted by mergeBackup
          try {
            const [script] = validateUserScriptRecords([row]);
            const size = Buffer.byteLength(JSON.stringify(scriptRecord(script))) + (count ? 1 : 0);
            if (bytes + size > MAX_USER_SCRIPT_STORAGE_BYTES) { oversized++; return false; }
            bytes += size;
            count++;
            return true;
          } catch {
            invalidScripts++;
            errors.scripts = encodeActionError(new NativeActionError('INVALID_INPUT'));
            return false;
          }
        });
      }
      const merged = backupFormat.mergeBackup({
        bookmarks: state.bookmarks, history: state.history, searchQueries: state.searchQueries,
        credentials: state.credentials, scripts: userScripts,
      }, preview.data, categories);
      const { next, added, skipped, duplicates, capacity } = merged;
      if (oversized) capacity.scripts += oversized;
      if (oversized || invalidScripts) skipped.scripts += oversized + invalidScripts;
      // 0.8.1：先在内存里为各类资料准备完整文件内容，再交给跨文件事务统一暂存、依次换入。
      // 任一步失败都会回滚本次已换入的文件并保持内存不变，回执按类别如实报告未导入。
      const planned = [];
      const prepared = {};
      const writeFailure = error => {
        const encoded = encodeActionError(error);
        return encoded.code === 'OPERATION_FAILED' ? encodeActionError(new NativeActionError('SAVE_FAILED')) : encoded;
      };
      const failKey = (key, error) => {
        skipped[key] += added[key];
        added[key] = 0;
        errors[key] = writeFailure(error);
      };
      const plan = (key, build) => {
        if (!Object.hasOwn(added, key) || !added[key]) return;
        try { planned.push({ key, ...build() }); }
        catch (error) { failKey(key, error); }
      };
      plan("bookmarks", () => ({
        file: dataPath("browser.json"),
        data: JSON.stringify({ bookmarks: next.bookmarks, settings: state.settings }, null, 2),
      }));
      plan("history", () => ({ file: dataPath("history.json"), data: JSON.stringify(next.history, null, 2) }));
      plan("searchQueries", () => ({ file: dataPath("search-queries.json"), data: JSON.stringify(next.searchQueries, null, 2) }));
      plan("credentials", () => {
        if (state.credentialsLocked) throw new NativeActionError('VAULT_LOCKED');
        if (!passwordVault) passwordVault = new VaultStore({ safeStorage, file: dataPath("passwords.enc") });
        const { rows, data } = passwordVault.encode(next.credentials);
        prepared.credentials = rows;
        return { file: dataPath("passwords.enc"), data };
      });
      plan("scripts", () => {
        const { validated, text } = prepareUserScripts(next.scripts);
        prepared.scripts = validated;
        return { file: dataPath("userscripts.json"), data: text, mode: 0o600 };
      });
      let rollbackFailed = false;
      if (planned.length) {
        try {
          await commitFiles(planned);
          for (const item of planned) {
            if (item.key === "bookmarks") { state.bookmarks = next.bookmarks; state.bookmarkRevision++; }
            else if (item.key === "history") { state.history = next.history; state.historyRevision++; }
            else if (item.key === "searchQueries") { state.searchQueries = next.searchQueries; state.searchQueryRevision++; }
            else if (item.key === "credentials") { state.credentials = prepared.credentials; state.credentialRevision++; }
            else if (item.key === "scripts") { userScripts = prepared.scripts; }
          }
        } catch (error) {
          rollbackFailed = !!error.rollbackFailed;
          const failure = rollbackFailed ? new NativeActionError('ROLLBACK_FAILED') : error.cause || error;
          for (const item of planned) failKey(item.key, failure);
        }
      }
      let settingsError = null;
      if (merged.settingsRestored) {
        if (rollbackFailed) settingsError = encodeActionError(new NativeActionError('ROLLBACK_FAILED'));
        else try {
          const applicable = Object.fromEntries(Object.entries(merged.settings)
            .filter(([k]) => Object.hasOwn(state.settings, k)));
          if (Object.entries(applicable).some(([k, v]) => JSON.stringify(state.settings[k]) !== JSON.stringify(v)))
            await dispatch("settings", applicable);
          if (!Object.keys(applicable).length && Object.keys(merged.settings).length)
            settingsError = encodeActionError(new NativeActionError('INVALID_INPUT'));
        } catch (error) { settingsError = writeFailure(error); }
      }
      if (rollbackFailed && merged.startSettings) errors.startSettings = encodeActionError(new NativeActionError('ROLLBACK_FAILED'));
      emitSnapshot();
      return { added, skipped, duplicates, capacity, errors, settingsRestored: merged.settingsRestored && !settingsError,
        settingsError, startSettings: rollbackFailed ? null : merged.startSettings };
    }
    case "cancelBackup":
      backupIO.clear();
      return null;
    case "previewUserScript":
      return userScriptMetadata(parseUserScript(payload.source));
    case "installUserScript":
      return installUserScript(payload.source);
    case "setUserScriptEnabled": {
      const script = userScriptById(payload.id);
      if (typeof payload.enabled !== "boolean") throw new Error("用户脚本启用状态必须为布尔值");
      saveUserScripts(userScripts.map((item) => item.id === script.id ? { ...item, enabled: payload.enabled } : item));
      if (!payload.enabled) forgetUserScriptRuntime(script.id);
      emitSnapshot();
      notify(payload.enabled ? "用户脚本已启用；请重新加载网页以运行。" : "用户脚本已关闭；已运行的代码需重新加载网页才会消失。");
      return null;
    }
    case "removeUserScript": {
      const script = userScriptById(payload.id);
      saveUserScripts(userScripts.filter((item) => item.id !== script.id));
      if (userScriptValues.delete(script.id)) {
        try { saveUserScriptValues(); } catch { warnUserScriptValuesOnce(); }
      }
      forgetUserScriptRuntime(script.id);
      emitSnapshot();
      notify("用户脚本已移除；已运行的代码需重新加载网页才会消失。");
      return null;
    }
    case "runUserScriptCommand": {
      const tab = activeTab();
      const wc = currentPage(tab, viewportRevision, payload);
      if (tab.isPrivate) throw new Error("无痕浏览不提供此项操作");
      const match = /^([0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}):(c[0-9]{1,3})$/.exec(String(payload.commandId || ""));
      if (!match) throw new Error("脚本命令无效");
      const script = userScripts.find((item) => item.id === match[1] && item.enabled);
      const nonce = script ? userScriptNonces.get(tab.id)?.get(script.id) : null;
      if (!script || !nonce) return false;
      const code = buildRuntimeInvoke(nonce, match[2]);
      const result = await wc.mainFrame.executeJavaScript(code, false);
      if (shutdownPhase !== "running" || activeTab() !== tab || tab.view?.webContents !== wc) return false;
      return result === true;
    }
    case "openDevTools":
      return openPageDevTools();
    case "settings": {
      const next = { ...state.settings };
      if (["light", "dark", "system"].includes(payload.theme))
        next.theme = payload.theme;
      if ([2, 4, 8, 16].includes(Number(payload.connections)))
        next.connections = Number(payload.connections);
      if (Object.hasOwn(payload, "searchTemplate")) {
        if (typeof payload.searchTemplate !== "string")
          throw new Error("搜索模板必须为文本");
        const value = payload.searchTemplate.trim();
        next.searchTemplate = value ? searchTemplate(value) : "";
      }
      if (payload.searchEngine === "custom") {
        if (!next.searchTemplate)
          throw new Error("请先填写自定义搜索模板");
        next.searchEngine = "custom";
      } else if (["bing", "duckduckgo"].includes(payload.searchEngine))
        next.searchEngine = payload.searchEngine;
      if (Object.hasOwn(payload, "downloadLimit")) {
        if (!DOWNLOAD_LIMITS.includes(payload.downloadLimit))
          throw new Error("无效的下载限速");
        next.downloadLimit = payload.downloadLimit;
      }
      if (Object.hasOwn(payload, "dns"))
        next.dns = dnsServers(payload.dns).join(",");
      for (const key of ['proxyKillSwitch', 'proxyDnsProtection']) {
        if (!Object.hasOwn(payload, key)) continue;
        if (typeof payload[key] !== 'boolean') throw new Error('网络保护开关无效');
        if ((networkBlocked() || state.proxy.enabled) && payload[key] !== next[key])
          throw new NativeActionError('NETWORK_BLOCKED', '请先明确断开代理再更改保护设置');
        next[key] = payload[key];
      }
      if (typeof payload.restoreSession === "boolean")
        next.restoreSession = payload.restoreSession;
      if (typeof payload.bookmarkBar === 'boolean') next.bookmarkBar = payload.bookmarkBar;
      if (typeof payload.credentialHints === 'boolean') {
        next.credentialHints = payload.credentialHints;
        if (!next.credentialHints) credentialSubmissions.clear();
        for (const tab of state.tabs) if (tab.view && !tab.isPrivate) tab.view.webContents.send('mica:credential-policy', next.credentialHints);
      }
      if (typeof payload.developerMode === "boolean")
        next.developerMode = payload.developerMode;
      if (typeof payload.webDebugging === "boolean")
        next.webDebugging = payload.webDebugging;
      if (typeof payload.autoSleep === "boolean")
        next.autoSleep = payload.autoSleep;
      if (Object.hasOwn(payload, "autoSleepMinutes")) {
        if (!AUTO_SLEEP_MINUTES.includes(payload.autoSleepMinutes))
          throw new Error("无效的自动休眠时间");
        next.autoSleepMinutes = payload.autoSleepMinutes;
      }
      if (Object.hasOwn(payload, "sleepAllow"))
        next.sleepAllow = autoSleepAllowList(payload.sleepAllow);
      if (!next.developerMode) next.webDebugging = false;
      if (next.searchEngine === "custom" && !next.searchTemplate)
        throw new Error("自定义搜索需要有效的搜索模板");
      const developerModeChanged = next.developerMode !== state.settings.developerMode;
      const dnsChanged = next.dns !== state.settings.dns;
      if (dnsChanged) {
        if (networkBlocked()) throw new Error(NETWORK_BLOCKED);
        if (state.proxy.enabled && strictResolver && dnsServers(next.dns).some(value => !value.startsWith('https://')))
          throw new NativeActionError('INVALID_INPUT', 'DNS 防泄漏已启用，请只使用 HTTPS 加密 DNS 或留空');
        try { next.dns = await applyDnsSetting(next.dns); }
        catch (error) {
          const fallbackDns = typeof error.fallbackDns === "string" ? error.fallbackDns : "";
          state.settings = { ...next, dns: fallbackDns };
          saveBrowserState();
          emitSnapshot();
          throw error;
        }
      }
      state.settings = next;
      downloadManager?.setRateLimit(next.downloadLimit);
      saveBrowserState();
      if (!next.developerMode) closePageDevTools();
      if (developerModeChanged) Menu.setApplicationMenu(createMicaMenu());
      applyTheme();
      emitSnapshot();
      return null;
    }
    case "download": {
      const url = String(payload.url || "");
      if (payload.headers) throw new Error("不接受网页自行注入的下载请求头");
      return addDownload(url);
    }
    case "downloadAction":
      if (networkBlocked() && ['resume', 'retry'].includes(payload.command)) throw new Error(NETWORK_BLOCKED);
      return downloadManager.action(
        String(payload.id || ""),
        String(payload.command || ""),
      );
    case "downloadBatch":
      if (networkBlocked() && ['resume', 'retry'].includes(payload.command)) throw new Error(NETWORK_BLOCKED);
      return downloadManager.batch(payload.ids, String(payload.command || ""));
    case "openDownload": {
      const item = downloadManager.items.find(
        (x) => x.id === String(payload.id),
      );
      if (!item || item.status !== "completed" || !fs.existsSync(item.path))
        throw new Error("下载文件不存在");
      const error = await shell.openPath(item.path);
      if (error) throw new Error("无法打开下载文件");
      return null;
    }
    case "openFolder":
      await shell.openPath(app.getPath("downloads"));
      return null;
    case "importProfile": {
      if (state.profiles.length >= 80)
        throw new Error("订阅数量已达上限（80 个）");
      const name = String(payload.name || "我的订阅")
        .trim()
        .slice(0, 60);
      if (!name) throw new Error("订阅名称不能为空");
      let body;
      if (String(payload.url || "").trim() && String(payload.yaml || "").trim())
        throw new Error("请只填写订阅地址或粘贴内容中的一项");
      if (String(payload.url || "").trim()) {
        body = await safeFetchExternal(payload.url, {
          maxBytes: 2 * 1024 * 1024,
          headers: {
            "User-Agent": "clash-verge/v2",
            Accept:
              "application/yaml, application/x-yaml, text/yaml, text/plain, */*",
          },
        });
      } else body = Buffer.from(String(payload.yaml || ""));
      const text = await require('./subscription.cjs').decodeSubscription(body, payload.format, payload.password, app.isPackaged);
      const { nodes, excludedUnsafeTls } = parseProfileImport(text);
      if (nodes.length > 3000) throw new Error("节点数量超出上限");
      const profile = {
        id: crypto.randomUUID(),
        name,
        updated: Date.now(),
        nodes,
        excludedUnsafeTls,
        selected: nodes[0].name,
      };
      await fsp.mkdir(dataPath("profiles"), { recursive: true });
      if (state.profiles.length >= 80) throw new Error("订阅数量已达上限（80 个）");
      atomicJson(dataPath("profiles", `${profile.id}.json`), profile);
      state.profiles.push(profile);
      emitSnapshot();
      return { id: profile.id, count: nodes.length, excludedUnsafeTls };
    }
    case "removeProfile": {
      const p = profileById(String(payload.id));
      if (state.proxy.profileId === p.id && (networkBlocked() || state.settings.proxyKillSwitch))
        throw new NativeActionError('NETWORK_BLOCKED', '请先明确断开代理再删除当前订阅');
      if (state.proxy.profileId === p.id) await stopCore();
      state.profiles = state.profiles.filter((x) => x.id !== p.id);
      await fsp.rm(dataPath("profiles", `${p.id}.json`), { force: true });
      emitSnapshot();
      return null;
    }
    case "connectProxy": {
      const p = profileById(String(payload.id));
      if (Object.hasOwn(payload, 'node')) {
        if (typeof payload.node !== 'string' || !p.nodes.some(node => node.name === payload.node))
          throw new NativeActionError('INVALID_INPUT', '代理节点无效');
        await startCore(p, payload.node);
      } else await startCore(p, p.selected);
      await saveProfiles();
      return null;
    }
    case "disconnectProxy": {
      await stopCore();
      if (state.settings.dns) {
        try { await applyDnsSetting(state.settings.dns); }
        catch (error) { state.settings.dns = ""; dnsResolver = null; saveBrowserState(); }
      }
      return null;
    }
    case "selectNode": {
      const name = String(payload.node || "");
      if (
        !state.proxy.enabled ||
        !state.profiles
          .find((p) => p.id === state.proxy.profileId)
          ?.nodes.some((n) => n.name === name)
      )
        throw new NativeActionError('INVALID_INPUT', "代理节点无效");
      const p = profileById(state.proxy.profileId);
      await startCore(p, name);
      p.selected = name;
      await saveProfiles();
      emitSnapshot();
      return null;
    }
    case "checkUpdate":
      return getUpdate();
    case "openRelease": {
      const url = String(payload.url || "");
      if (
        !validExternal(url, { httpsOnly: true }) ||
        !url.startsWith("https://github.com/smcloudcat/mica/releases/")
      )
        throw new Error("只允许打开 Mica 官方 GitHub 发布页");
      await shell.openExternal(url);
      return null;
    }
    case "openExternal": {
      const url = httpUrl(String(payload.url || ""), true);
      if (!(
        url === "https://github.com/smcloudcat/mica" ||
        url.startsWith("https://github.com/smcloudcat/mica/")
      ))
        throw new Error("只能打开 Mica 官方 GitHub 页面");
      await shell.openExternal(url);
      return null;
    }
    case "window":
      if (!mainWindow) throw new Error("窗口不存在");
      if (payload.command === "minimize") mainWindow.minimize();
      else if (payload.command === "maximize")
        mainWindow.isMaximized()
          ? mainWindow.unmaximize()
          : mainWindow.maximize();
      else if (payload.command === "close") mainWindow.close();
      else throw new Error("窗口操作无效");
      return null;
    default:
      throw new Error("不支持的操作");
  }
}
async function featureTest() {
  const assert = require("node:assert/strict");
  let featureUrl = "https://feature.mica.example/demo?mode=local#test";
  let featureDocument = 0;
  const page = "<!doctype html><meta charset=utf-8><title>Mica local feature fixture</title><body><h1>Local fixture</h1><script>window.__micaPageMarker='main-world';window.__micaPageSawEarly=window.__micaEarly?window.__micaEarly.ready:'none';</script></body>";
  // No DNS, subscriptions, release API or external servers are used by this opt-in test.
  const respond = (request) => {
    const url = new URL(request.url);
    if (url.hostname !== "feature.mica.example") throw new Error("FEATURE_UNEXPECTED_NETWORK");
    return new Response(page, { headers: { "content-type": "text/html; charset=utf-8" } });
  };
  partition.protocol.handle("https", respond);
  partition.protocol.handle("http", respond);
  const originalDialog = dialog.showMessageBox;
  let confirmInstall = false;
  let installConfirmations = 0;
  dialog.showMessageBox = async (_owner, options) => {
    assert.equal(options.title, "安装用户脚本");
    assert.equal(options.defaultId, 0);
    assert.equal(options.cancelId, 0);
    assert.match(options.detail, /并非与网站隔离的沙箱/);
    assert.match(options.detail, /https:\/\/feature\.mica\.example\/\*/);
    installConfirmations++;
    return { response: confirmInstall ? 1 : 0 };
  };
  const waitFor = async (wc, expression, label = "condition") => {
    const result = await wc.executeJavaScript(`new Promise((resolve) => {
      const end = Date.now() + 10000;
      const check = () => { try { if (${expression}) return resolve(true); } catch {}
        if (Date.now() >= end) return resolve(false); setTimeout(check, 25); };
      check();
    })`);
    assert.equal(result, true, `FEATURE_CONDITION_TIMEOUT_${label}`);
  };
  const eventAfter = (emitter, name, action) => new Promise((resolve, reject) => {
    const timer = setTimeout(() => { emitter.removeListener(name, done); reject(new Error(`FEATURE_EVENT_TIMEOUT_${name}`)); }, 10000);
    function done() { clearTimeout(timer); resolve(); }
    emitter.once(name, done);
    try { action(); } catch (error) { clearTimeout(timer); emitter.removeListener(name, done); reject(error); }
  });
  try {
    if (mainWindow.webContents.isLoadingMainFrame()) await new Promise((resolve, reject) => {
      mainWindow.webContents.once("did-finish-load", resolve);
      mainWindow.webContents.once("did-fail-load", () => reject(new Error("FEATURE_UI_LOAD_FAILED")));
    });
    await waitFor(mainWindow.webContents, "document.querySelector('[data-testid=\"open-scripts\"]')", "ui-ready");
    assert.equal(state.settings.developerMode, false);
    assert.equal(state.settings.webDebugging, false);
    await assert.rejects(dispatch("openDevTools"), /开发者模式/);
    const tab = activeTab();
    const loadFixture = async () => {
      featureUrl = `https://feature.mica.example/demo?mode=local&document=${++featureDocument}#test`;
      // The home tab has no native view until its first navigation. loadURL may
      // resolve at did-finish-load, before did-stop-loading triggers injection.
      await navigateTab(tab, featureUrl);
      if (tab.error) throw new Error("FEATURE_FIXTURE_LOAD_FAILED");
      if (tab.loading) await eventAfter(tab.view.webContents, "did-stop-loading", () => {});
      assert.equal(tab.view.webContents.getURL(), featureUrl);
    };
    await loadFixture();
    assert.equal(tab.error, "");
    const wc = tab.view.webContents;
    assert.equal(await wc.executeJavaScript("typeof window.mica + ':' + typeof require + ':' + typeof process"), "undefined:undefined:undefined");
    await require("./page-source-test.cjs").run({ wc, owner: mainWindow, dispatch, snapshot, eventAfter });
    const source = [
      "// ==UserScript==", "// @name Mica local feature fixture", "// @version 1.0.0",
      "// @match https://feature.mica.example/*", "// @grant none", "// @run-at document-end", "// @noframes",
      "// ==/UserScript==", "window.__micaFeatureRuns=(window.__micaFeatureRuns||0)+1;",
      "document.body.dataset.micaFeature=window.__micaPageMarker;",
    ].join("\n");
    const preview = await dispatch("previewUserScript", { source });
    assert.deepEqual(Object.keys(preview).sort(), ["description", "excludeMatches", "grants", "matches", "name", "requires", "runAt", "version"]);
    const requirePreview = await dispatch("previewUserScript", { source: source.replace("// @grant none", "// @require https://cdn.example.org/lib.js\n// @grant none") });
    assert.deepEqual(requirePreview.requires, ["https://cdn.example.org/lib.js"]);
    await assert.rejects(dispatch("previewUserScript", { source: source.replace("// @grant none", "// @require http://127.0.0.1/x.js\n// @grant none") }), /HTTPS/);
    assert.equal(await dispatch("installUserScript", { source }), null);
    assert.equal(snapshot().scripts.length, 0);
    confirmInstall = true;
    const script = await dispatch("installUserScript", { source });
    assert.equal(script.enabled, false);
    assert.equal(installConfirmations, 2);
    assert.equal(JSON.stringify(snapshot()).includes("__micaFeatureRuns"), false);
    assert.deepEqual(Object.keys(JSON.parse(fs.readFileSync(dataPath("userscripts.json"), "utf8"))[0]).sort(), ["enabled", "id", "source"]);
    loadUserScripts();
    assert.equal(userScripts[0].enabled, false);
    await dispatch("setUserScriptEnabled", { id: script.id, enabled: true });
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns||0"), 0, "FEATURE_SCRIPT_UNEXPECTEDLY_ACTIVE");
    await loadFixture();
    await waitFor(wc, "window.__micaFeatureRuns===1", "script-injected");
    assert.equal(await wc.executeJavaScript("document.body.dataset.micaFeature"), "main-world");
    assert.equal(await wc.executeJavaScript(buildUserScriptInjection(userScripts[0], featureUrl)), "skipped");
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns"), 1);
    const staleRunner = buildUserScriptInjection({ ...userScripts[0], id: crypto.randomUUID() }, featureUrl);
    await wc.executeJavaScript("history.replaceState(null,'','/another')");
    assert.equal(await wc.executeJavaScript(staleRunner), "skipped");
    await dispatch("setUserScriptEnabled", { id: script.id, enabled: false });
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns"), 1);
    await loadFixture();
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns||0"), 0, "FEATURE_SCRIPT_UNEXPECTEDLY_ACTIVE");
    await dispatch("setUserScriptEnabled", { id: script.id, enabled: true });
    await loadFixture();
    await waitFor(wc, "window.__micaFeatureRuns===1", "script-injected");
    await dispatch("removeUserScript", { id: script.id });
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns"), 1);
    await loadFixture();
    assert.equal(await wc.executeJavaScript("window.__micaFeatureRuns||0"), 0, "FEATURE_SCRIPT_UNEXPECTEDLY_ACTIVE");
    assert.equal(snapshot().scripts.length, 0);
    const earlySource = [
      "// ==UserScript==", "// @name Mica early feature fixture", "// @version 1.0.0",
      "// @match https://feature.mica.example/*", "// @grant GM_getValue", "// @grant GM_setValue",
      "// @grant GM_registerMenuCommand", "// @run-at document-start",
      "// ==/UserScript==", "window.__micaEarly={ready:document.readyState,href:location.href};",
      "GM_setValue('early', { at: window.__micaEarly.ready });",
      "GM_registerMenuCommand('执行测试命令', function () { window.__micaCommand=(window.__micaCommand||0)+1; });",
    ].join("\n");
    const earlyPreview = await dispatch("previewUserScript", { source: earlySource });
    assert.deepEqual(earlyPreview.grants, ["GM_getValue", "GM_setValue", "GM_registerMenuCommand"]);
    assert.equal(earlyPreview.runAt, "document-start");
    confirmInstall = true;
    const earlyScript = await dispatch("installUserScript", { source: earlySource });
    assert.equal(earlyScript.enabled, false);
    await dispatch("setUserScriptEnabled", { id: earlyScript.id, enabled: true });
    await loadFixture();
    await waitFor(wc, "window.__micaPageSawEarly==='loading'", "document-start-script");
    assert.equal(await wc.executeJavaScript("window.__micaEarly.href"), wc.getURL());
    assert.equal(await wc.executeJavaScript("window.__micaCommand||0"), 0);
    const waitUntil = async (check, label) => {
      const end = Date.now() + 8000;
      while (Date.now() < end) {
        if (await check()) return;
        await new Promise((resolve) => setTimeout(resolve, 100));
      }
      throw new Error(`FEATURE_WAIT_TIMEOUT_${label}`);
    };
    await waitUntil(() => {
      const row = snapshot().tabs.find((item) => item.id === tab.id);
      return row && row.scriptCommands && row.scriptCommands.length === 1 && row.scriptCommands[0].caption === "执行测试命令";
    }, "script-command");
    await waitUntil(() => {
      try { return fs.readFileSync(dataPath("userscript-values.json"), "utf8").includes('"early"'); }
      catch { return false; }
    }, "script-values");
    const earlyCommand = snapshot().tabs.find((item) => item.id === tab.id).scriptCommands[0];
    const earlyBinding = { tabId: tab.id, expectedUrl: wc.getURL(), viewportRevision: snapshot().viewportRevision,
      documentRevision: tab.documentRevision, commandId: earlyCommand.id };
    assert.equal(await dispatch("runUserScriptCommand", earlyBinding), true);
    assert.equal(await wc.executeJavaScript("window.__micaCommand"), 1);
    assert.equal(await wc.executeJavaScript("window.__micaEarly.ready"), "loading");
    await dispatch("removeUserScript", { id: earlyScript.id });
    assert.equal(fs.readFileSync(dataPath("userscript-values.json"), "utf8").includes('"early"'), false);
    await dispatch("settings", { developerMode: true });
    await eventAfter(wc, "devtools-opened", () => { void dispatch("openDevTools"); });
    assert.equal(wc.isDevToolsOpened(), true);
    assert.equal(mainWindow.webContents.isDevToolsOpened(), false);
    // Electron omits the disabled devTools preference from its serialized snapshot.
    // Verify the behavior directly rather than treating an omitted field as enabled.
    mainWindow.webContents.openDevTools({ mode: "detach" });
    assert.equal(mainWindow.webContents.isDevToolsOpened(), false, "FEATURE_TRUSTED_UI_DEVTOOLS_BLOCKED");
    await eventAfter(wc, "devtools-closed", () => { void dispatch("settings", { developerMode: false }); });
    assert.equal(wc.isDevToolsOpened(), false);
    await assert.rejects(dispatch("openDevTools"), /开发者模式/);
    for (const theme of ["dark", "light", "system"]) {
      await dispatch("settings", { theme });
      assert.equal(nativeTheme.themeSource, theme);
      const dark = theme === "dark" || (theme === "system" && nativeTheme.shouldUseDarkColors);
      await waitFor(wc, `matchMedia('(prefers-color-scheme: dark)').matches === ${dark}`, `web-theme-${theme}`);
      await waitFor(mainWindow.webContents, `document.documentElement.dataset.theme === ${JSON.stringify(dark ? "dark" : "light")}`, `ui-theme-${theme}`);
    }
    await dispatch("settings", { developerMode: true });
    await navigateTab(tab, "mica://newtab");
    await assert.rejects(dispatch("openDevTools"), /普通网页/);
    const inputEvent = { preventDefault() { this.prevented = true; }, prevented: false };
    developerShortcut(inputEvent, { key: "F12" });
    assert.equal(inputEvent.prevented, true);
    assert.equal(mainWindow.webContents.isDevToolsOpened(), false);
    await dispatch("settings", { developerMode: false });
    send({ type: "ui", command: "scripts" });
    await waitFor(mainWindow.webContents, "document.querySelector('[data-testid=\"script-source\"]')", "scripts-panel");
    // Validate actual layout metrics at narrow and desktop widths, not just body overflow.
    mainWindow.setMinimumSize(340, 500);
    for (const width of [395, 627, 820, 1430]) {
      mainWindow.setContentSize(width, 900);
      await new Promise(resolve => setTimeout(resolve, 120));
      const viewport = await mainWindow.webContents.executeJavaScript("({width:innerWidth,height:innerHeight,dpr:devicePixelRatio})");
      console.log("MICA_FEATURE_VIEWPORT", JSON.stringify({requestedWidth:width,content:mainWindow.getContentBounds(),zoom:mainWindow.webContents.getZoomFactor(),...viewport}));
      assert.ok(Math.abs(viewport.width - width) <= 1, `FEATURE_VIEWPORT_${width}`);
      for (const panel of ["scripts", "settings"]) {
        if (panel === "scripts") send({ type: "ui", command: "scripts" });
        else {
          await mainWindow.webContents.executeJavaScript("document.querySelector('[data-testid=\"more-menu-button\"]').click()");
          await waitFor(mainWindow.webContents, "document.querySelector('[data-testid=\"more-settings\"]')", "more-menu-settings");
          await mainWindow.webContents.executeJavaScript("document.querySelector('[data-testid=\"more-settings\"]').click()");
        }
        await waitFor(mainWindow.webContents, panel === "scripts" ? "document.querySelector('[data-testid=\"scripts-panel\"]')" : "document.querySelector('[data-testid=\"settings-home\"]')", `layout-panel-${panel}`);
        const metrics = await mainWindow.webContents.executeJavaScript(`new Promise(resolve=>requestAnimationFrame(()=>requestAnimationFrame(()=>{
          const selectors=['.app','.main-shell','.page-area','.panel-page'];
          const boxes=selectors.map(selector=>{const el=document.querySelector(selector),r=el.getBoundingClientRect();return {selector,width:Math.round(r.width),scrollWidth:el.scrollWidth,clientWidth:el.clientWidth,height:el.clientHeight,scrollHeight:el.scrollHeight};});
          const el=document.querySelector('.panel-page');el.scrollTop=80;
          resolve({width:innerWidth,boxes,scrollTop:el.scrollTop});
        })))`);
        console.log("MICA_FEATURE_LAYOUT", JSON.stringify({ panel, ...metrics }));
        for (const box of metrics.boxes) {
          assert.ok(box.width <= viewport.width + 1, `FEATURE_LAYOUT_WIDTH_${panel}_${width}_${box.selector}`);
          assert.ok(box.scrollWidth <= box.clientWidth + 1, `FEATURE_LAYOUT_OVERFLOW_${panel}_${width}_${box.selector}`);
        }
        const box = metrics.boxes.at(-1);
        if (box.scrollHeight > box.height + 80) assert.ok(metrics.scrollTop > 0, `FEATURE_LAYOUT_SCROLL_${panel}_${width}`);
      }
    }
    await assert.rejects(dispatch("settings", { dns: "127.0.0.1" }), /公网/);
    await assert.rejects(dispatch("settings", { dns: "dns.example.com" }), /公网/);
    assert.equal(state.settings.dns, "");

    // Clipboard write permission for ordinary pages, password fill/capture and
    // confirmed custom-scheme handoff (never opens a real external program).
    const featureCredentialsTabId = await newTab(undefined, false);
    const featureCredentialsTab = state.tabs.find(t => t.id === featureCredentialsTabId);
    await navigateTab(featureCredentialsTab, "https://feature.mica.example/credential-form");
    await waitFor(featureCredentialsTab.view.webContents, "location.pathname === '/credential-form' && document.readyState === 'complete'", "credential-fixture");
    // Automated runs can hold the background-window foreground lock; focus
    // emulation isolates permission behavior from the OS window activation state.
    const credentialDebugger = featureCredentialsTab.view.webContents.debugger;
    try {
      credentialDebugger.attach("1.3");
      await credentialDebugger.sendCommand("Emulation.setFocusEmulationEnabled", { enabled: true });
    } catch {}
    await featureCredentialsTab.view.webContents.executeJavaScript("document.body.insertAdjacentHTML('beforeend','<form><input name=login type=text><input name=pw type=password></form>')");
    try {
      const clipWrite = await featureCredentialsTab.view.webContents.executeJavaScript(
        "navigator.clipboard.writeText('mica-clipboard-ok').then(() => 'ok', e => 'err:' + e.name + ':' + e.message)", true);
      assert.equal(clipWrite, "ok", `FEATURE_CLIPBOARD_WRITE_DENIED:${clipWrite}`);
      // A native copy may finish after the renderer returns. Never include clipboard contents in assertion logs.
      await waitUntil(async () => (await clipboard.readText()) === "mica-clipboard-ok", "clipboard-write");
      const clipRead = await featureCredentialsTab.view.webContents.executeJavaScript(
        "navigator.clipboard.readText().then(() => 'allowed', e => 'denied')", true);
      assert.equal(clipRead, "denied", "FEATURE_CLIPBOARD_READ_MUST_STAY_DENIED");
    } finally {
      try { credentialDebugger.detach(); } catch {}
    }

    const savedCredential = await dispatch("saveCredential", { revision: state.credentialRevision, credential: { label: "Feature Login", url: "https://feature.mica.example/login", username: "feature-user", password: "Feature-Pass-9" } });
    const pageArgs = { tabId: featureCredentialsTab.id, viewportRevision, documentRevision: featureCredentialsTab.documentRevision ?? 0, expectedUrl: featureCredentialsTab.url };
    const fillResult = await dispatch("fillCredential", { ...pageArgs, id: savedCredential.id });
    assert.equal(fillResult.filledPassword, true);
    assert.equal(await featureCredentialsTab.view.webContents.executeJavaScript("document.querySelector('input[type=password]').value"), "Feature-Pass-9");
    const captureResult = await dispatch("captureCredential", pageArgs);
    assert.equal(captureResult.username, "feature-user");
    assert.ok(!("password" in snapshot().credentials[0]) && JSON.stringify(snapshot()).indexOf("Feature-Pass-9") === -1);

    const externalOpened = [];
    const originalShellOpen = shell.openExternal;
    const credentialDialogMock = dialog.showMessageBox;
    shell.openExternal = async url => { externalOpened.push(url); };
    dialog.showMessageBox = async () => ({ response: 0 });
    try {
      let schemePrevented = false;
      featureCredentialsTab.view.webContents.emit("will-navigate", { preventDefault() { schemePrevented = true; } }, "magpie://import?name=Krill&key=feature-demo");
      assert.equal(schemePrevented, true);
      await new Promise(resolve => setTimeout(resolve, 60));
      assert.deepEqual(externalOpened, ["magpie://import?name=Krill&key=feature-demo"]);
    } finally {
      shell.openExternal = originalShellOpen;
      dialog.showMessageBox = credentialDialogMock;
    }
    await dispatch("removeCredential", { revision: state.credentialRevision, id: savedCredential.id });
    closeTab(featureCredentialsTabId);
    console.log(`MICA_FEATURES_OK version=${app.getVersion()} userscripts=validated developerMode=webpage-only theme=system-aware network=local-memory dns=validated clipboard=write-ok credential=fill-capture externalScheme=confirmed`);
  } finally {
    dialog.showMessageBox = originalDialog;
    partition.protocol.unhandle("https");
    partition.protocol.unhandle("http");
  }
  app.quit();
}
async function smokeTest() {
  await new Promise((resolve, reject) => {
    if (!mainWindow.webContents.isLoading()) return resolve();
    mainWindow.webContents.once("did-finish-load", resolve);
    mainWindow.webContents.once("did-fail-load", (_event, code, message) =>
      reject(new Error(`${code} ${message}`)),
    );
  });
  const page = mainWindow.webContents.getURL();
  if (process.argv.includes("--smoke-test"))
    await mainWindow.webContents.executeJavaScript(
      "new Promise(resolve=>{let n=0;const t=setInterval(()=>{if(document.querySelector('.app')||++n>200){clearInterval(t);resolve(true)}},50)})",
    );
  if (!page.includes("index.html") && !isDev)
    throw new Error("桌面资源未正确加载");
  if (!activeTab()) throw new Error("新建标签页失败");
  if (!state.proxy.coreAvailable) throw new Error("未找到已打包的 mihomo 核心");
  const tab = activeTab();
  await navigateTab(tab, "https://example.com");
  if (tab.error) throw new Error(tab.error);
  if (!tab.view.webContents.getTitle().includes("Example"))
    throw new Error("真实 HTTPS 网页未能加载");
  console.log(
    `MICA_SMOKE_NAVIGATION_OK page=${page} title=${tab.view.webContents.getTitle()} core=${state.proxy.coreAvailable}`,
  );
  console.log(
    `MICA_SMOKE_BRIDGE_ISOLATION=${await tab.view.webContents.executeJavaScript("typeof window.mica")}`,
  );
  const testProfile = {
    id: crypto.randomUUID(),
    name: "Smoke-only dummy",
    nodes: parseProfile(
      "proxies:\n  - name: Smoke dummy\n    type: trojan\n    server: example.com\n    port: 443\n    password: smoke-test-only\n",
    ),
  };
  await startCore(testProfile);
  if (!state.proxy.enabled) throw new Error("mihomo startup failed");
  console.log(
    "MICA_SMOKE_MIHOMO_OK dummy node; outbound connectivity not asserted",
  );
  await stopCore();
  if (process.env.MICA_DNS_LIVE_TEST === "1") {
    const doh = "https://dns.alidns.com/dns-query";
    await dispatch("settings", { dns: doh });
    if (state.settings.dns !== doh) throw new Error("Verified DoH setting was not persisted");
    await navigateTab(tab, "https://example.com/");
    if (tab.error || !tab.view.webContents.getTitle().includes("Example"))
      throw new Error("Real HTTPS tab navigation failed under custom DoH: " + (tab.error || tab.url));
    // Switching to an unreachable upstream must fail and fall back to system DNS, never leaving dead proxy.
    let rejected = false;
    try { await dispatch("settings", { dns: "https://223.5.5.5:1/dns-query" }); } catch { rejected = true; }
    if (!rejected) throw new Error("Unreachable custom DNS was accepted");
    if (state.settings.dns !== "") throw new Error("Failed custom DNS was not rolled back to system DNS: " + state.settings.dns);
    const resolvedProxy = await partition.resolveProxy("http://www.qq.com/");
    if (/127\.0\.0\.1/.test(resolvedProxy) && proxyConfig?.proxyRules) throw new Error("Session still pinned to dead DNS proxy: " + resolvedProxy);
    await navigateTab(tab, "https://example.com/");
    if (tab.error || !tab.view.webContents.getTitle().includes("Example"))
      throw new Error("Browsing did not recover after DNS rollback: " + (tab.error || tab.url));
    const pinned = await publicLookup("www.baidu.com");
    if (!pinned || !pinned.address) throw new Error("publicLookup failed after custom DNS test");
    console.log("MICA_DNS_LIVE_OK doh=verified badRejected=true fallback=system browsing=recovered");
  }
  const update=await getUpdate();console.log(`MICA_SMOKE_GITHUB_UPDATE_OK available=${update.available}`);
  await navigateTab(tab, "mica://newtab");
  if (tab.visible) throw new Error("Home did not hide native view");
  await newTab();
  saveSessionState();
  console.log(
    `MICA_SMOKE_OK platform=${process.platform} electron=${process.versions.electron} chromium=${process.versions.chrome} version=${app.getVersion()} title=${tab.title} core=${state.proxy.coreAvailable}`,
  );
  app.quit();
}
app.whenReady().then(async () => {
  if (!ownsProfile) return;
  try {
    if (process.platform === "win32") app.setAppUserModelId("cn.czzu.mica");
    initializeState();
    applyTheme();
    nativeTheme.on("updated", applyTheme);
    Menu.setApplicationMenu(createMicaMenu());
    await initializePartition();
    createWindow();
    state.proxy.coreAvailable = fs.existsSync(coreExecutable());
    await restoreProxyConnection();
    if (shutdownPhase !== 'running') return;
    let dnsStartupNotice = "";
    // Resolve custom DNS (or fall back cleanly) before restored session tabs start loading,
    // so they never hit the previous session's stale proxy port.
    if (state.settings.dns && !networkBlocked() && !state.proxy.enabled) {
      // The window is already interactive. Serialize startup with user changes.
      networkChange = applyDnsSetting(state.settings.dns);
      try { state.settings.dns = await networkChange; }
      catch (error) {
        state.settings.dns = typeof error.fallbackDns === "string" ? error.fallbackDns : "";
        saveBrowserState();
        dnsStartupNotice = "自定义 DNS 在当前网络不可用，已自动恢复为系统 DNS";
      } finally { networkChange = null; }
      if (shutdownPhase !== 'running') return;
    }
    await initializeTabs();
    externalLinksReady = true;
    flushExternalLinks();
    if (dnsStartupNotice) setTimeout(() => { if (shutdownPhase === "running") notify(dnsStartupNotice, true); }, 1500);
    setInterval(() => { void runAutoSleep(); }, 30000);
    startUserScriptPolling();
    emitSnapshot();
    if (powerSaveBlocker) {
      try {
        const id = powerSaveBlocker.start("prevent-app-suspension");
        app.once("will-quit", () => powerSaveBlocker.stop(id));
      } catch {}
    }
    if (mediaTestEnabled) {
      await require("./media-test.cjs").run({
        dispatch, activeTab, snapshot, partition, window: mainWindow, dataPath, dialog, state,
      });
      app.quit();
    } else if (privacyTestEnabled) {
      await require("./privacy-test.cjs").run({
        dispatch, activeTab, snapshot, partition, window: mainWindow, dataPath, dialog,
        privateSession: () => privateGroup?.session, cleanup: () => lastPrivateCleanup,
      });
      app.quit();
    } else if (featureTestEnabled) await featureTest();
    else if (liveProxyTest) {
      const subscription = liveSubscription, password = livePassword;
      liveSubscription = null;
      livePassword = null;
      await require("./live-proxy-test.cjs").run({
        dispatch, activeTab, navigateTab, partition, controller: sendController,
        downloads: downloadManager, profileById, startCore, stopCore, addDownload,
        version: app.getVersion(), subscription, password, snapshot,
      });
      app.quit();
    } else if (process.argv.includes("--smoke-test")) await smokeTest();
  } catch (error) {
    if (mediaTestEnabled) {
      console.error("MICA_MEDIA_FAILED", String(error?.stack || error?.message || "Unknown").slice(0, 750));
      app.exit(1);
      return;
    }
    if (privacyTestEnabled) {
      console.error("MICA_PRIVACY_FAILED", String(error?.stack || error?.message || "Unknown").slice(0, 750));
      app.exit(1);
      return;
    }
    if (featureTestEnabled) {
      console.error("MICA_FEATURES_FAILED", String(error?.message || "FEATURE_TEST_FAILURE").slice(0, 300));
      app.exit(1);
      return;
    }
    if (liveProxyTest) {
      liveSubscription = null;
      livePassword = null;
      console.error("MICA_PRIVATE_LIVE_FAILED", require("./live-proxy-test.cjs").safeError(error));
      app.exit(1);
      return;
    }
    console.error("MICA_STARTUP_FAILED", error?.constructor?.name || "Error");
    if (mainWindow && !mainWindow.isDestroyed()) mainWindow.destroy();
    process.exitCode = 1;
    app.quit();
  }
});
app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
app.on("activate", () => {
  if (!ownsProfile || shutdownPhase !== "running") return;
  if (!mainWindow) { createWindow(); void initializeTabs().then(() => { externalLinksReady = true; flushExternalLinks(); emitSnapshot(); }); }
  else focusExistingWindow();
});
app.on("before-quit", (event) => {
  if (!ownsProfile || shutdownPhase === "complete") return;
  translations.cancelAll();
  credentialSubmissions.clear();
  event.preventDefault();
  if (shutdownPromise) return;
  shutdownPhase = "closing";
  shutdownPromise = (async () => {
    try {
      if (networkChange) await networkChange.catch(() => {});
      const results = await Promise.allSettled([
        drainPrivateSessions(),
        flushAllUserScripts(),
        downloadManager?.shutdown(),
        saveProfiles(),
      ]);
      if (results.some((item) => item.status === "rejected")) console.error("MICA_SHUTDOWN_SAVE_FAILED");
      if (dnsCore) await stopDnsCore();
      if (coreProcess || coreCfgFile) await stopCore(true);
    } catch {
      console.error("MICA_SHUTDOWN_CLEANUP_FAILED");
    } finally {
      shutdownPhase = "complete";
      app.quit();
    }
  })();
});
ipcMain.on('mica:credential-monitor', (event, url) => {
  let result = null;
  try {
    const tab = state.tabs.find(item => item.view?.webContents === event.sender);
    if (shutdownPhase === 'running' && tab && !tab.isPrivate && !state.credentialsLocked &&
        event.senderFrame === event.sender.mainFrame && typeof url === 'string' && credentialStoreLib.credentialOrigin(url))
      result = {program: `(${credentialMonitor})(report,${credentialForm},enabled);`, enabled: state.settings.credentialHints !== false};
  } catch {}
  event.returnValue = result;
});
ipcMain.on('mica:credential-submitted', (event, value) => {
  let received = false;
  try {
    const tab = activeTab();
    if (shutdownPhase === 'running' && tab && tab.view?.webContents === event.sender && event.senderFrame === event.sender.mainFrame &&
        tab.visible && state.settings.credentialHints !== false && !state.credentialsLocked && mainWindow?.isFocused() &&
        event.sender.getURL() === value?.url) received = credentialSubmissions.receive(tab, value);
  } catch {}
  event.returnValue = received;
});
ipcMain.on("mica:userscript-start", (event, url) => {
  let code = "";
  try {
    if (shutdownPhase === "running" && typeof url === "string") {
      const tab = state.tabs.find((item) => item.view?.webContents === event.sender);
      if (tab && !tab.isPrivate && !tab.restored && event.senderFrame && event.senderFrame === event.sender.mainFrame) {
        const nonces = tabUserScriptNonces(tab);
        const values = new Map();
        for (const script of userScripts) {
          if (!script.enabled || script.runAt !== "document-start") continue;
          userScriptNonce(tab, script.id);
          values.set(script.id, valuesForScript(script.id));
        }
        code = buildDocumentStartInjection(userScripts, url, { nonces, values });
      }
    }
  } catch {
    code = "";
  }
  event.returnValue = code;
});
ipcMain.handle("mica:invoke", async (event, action, payload) => {
  if (
    !mainWindow ||
    mainWindow.isDestroyed() ||
    event.sender !== mainWindow.webContents ||
    event.senderFrame !== mainWindow.webContents.mainFrame
  )
    return { micaError: encodeActionError(new NativeActionError('PERMISSION_DENIED')) };
  if (shutdownPhase !== "running" && !["snapshot", "viewport"].includes(action))
    return { micaError: encodeActionError(new NativeActionError('BRIDGE_UNAVAILABLE')) };
  if (typeof action !== "string" || action.length > 40)
    return { micaError: encodeActionError(new NativeActionError('INVALID_INPUT')) };
  const clean =
    payload && typeof payload === "object" && !Array.isArray(payload)
      ? payload
      : {};
  try {
    return await dispatch(action, clean);
  } catch (error) {
    // Passive hints race with tab changes, navigation and loss of window focus.
    if (action === 'credentialHint') return null;
    // The renderer reports invocation failures in their originating tab. A
    // second, unscoped toast could arrive after the user left private mode.
    return { micaError: encodeActionError(error) };
  }
});
