const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { EventEmitter } = require("node:events");
const {
  parseUserScript, matchesUserScript, buildUserScriptInjection, buildDocumentStartInjection,
  buildUserScriptStartHandler, buildRuntimePoll, buildRuntimeInvoke, parsePollResult,
  applyScriptValueChanges, validateUserScriptValueRecords,
  MAX_USER_SCRIPTS, MAX_USER_SCRIPT_BYTES, MAX_USER_SCRIPT_METADATA_BYTES,
  MAX_USER_SCRIPT_STORAGE_BYTES, MAX_USER_SCRIPT_PATTERNS, MAX_USER_SCRIPT_PATTERN_LENGTH,
  MAX_USER_SCRIPT_VALUE_BYTES, MAX_USER_SCRIPT_VALUES_BYTES, MAX_USER_SCRIPT_VALUE_KEYS,
  MAX_USER_SCRIPT_VALUE_KEY_LENGTH, SUPPORTED_GRANTS,
} = require("../shared/userscripts.cjs");

function sourceFor(lines = [], body = "window.runs = (window.runs || 0) + 1;") {
  return ["// ==UserScript==", "// @name Safe example", "// @match https://example.com/*", ...lines, "// ==/UserScript==", body].join("\n");
}
function installed(source = sourceFor(), fields = {}) {
  return { ...parseUserScript(source), id: crypto.randomUUID(), enabled: true, ...fields };
}
function pageContext(url = "https://example.com/demo?x=1#part", readyState = "complete") {
  const parsed = new URL(url);
  const document = { readyState };
  const location = { href: url, protocol: parsed.protocol, hostname: parsed.hostname, pathname: parsed.pathname, search: parsed.search };
  const context = { document, URL, location, runs: 0 };
  context.window = context;
  context.top = context;
  context.self = context;
  vm.createContext(context);
  return context;
}

test("userscript limits and minimal metadata are explicit and source is never evaluated while parsing", () => {
  assert.deepEqual([MAX_USER_SCRIPTS, MAX_USER_SCRIPT_BYTES, MAX_USER_SCRIPT_METADATA_BYTES,
    MAX_USER_SCRIPT_STORAGE_BYTES, MAX_USER_SCRIPT_PATTERNS, MAX_USER_SCRIPT_PATTERN_LENGTH],
  [50, 262144, 16384, 16777216, 64, 512]);
  const source = sourceFor([], "throw new Error('not evaluated');");
  assert.deepEqual(parseUserScript(source), {
    name: "Safe example", version: "1.0", description: "",
    matches: ["https://example.com/*"], excludeMatches: [], requires: [], grants: [], runAt: "document-end", source,
  });
});

test("metadata permits only an initial BOM, leading whitespace, blank comments and CRLF/LF/CR", () => {
  const source = "\uFEFF \t\r\n\n" + sourceFor([
    "//", "  ", "// @version 1.2.3", "// @description 示例脚本 😀", "// @namespace example",
    "// @grant none", "// @run-at document-idle", "// @noframes",
    "// @exclude-match https://example.com/private/*",
  ]);
  for (const newline of ["\n", "\r", "\r\n"]) {
    const parsed = parseUserScript(source.replace(/\r\n|\r|\n/g, newline));
    assert.equal(parsed.version, "1.2.3");
    assert.equal(parsed.description, "示例脚本 😀");
    assert.deepEqual(parsed.excludeMatches, ["https://example.com/private/*"]);
  }
  for (const bad of [
    "alert(1);\n" + sourceFor(), "// ordinary comment\n" + sourceFor(),
    "/* ==UserScript== */\n" + sourceFor(), sourceFor().replace("==/UserScript==", "missing"),
    " \uFEFF\n" + sourceFor(), sourceFor(["// @name Other"]),
    sourceFor(["// @version 1", "// @version 2"]), sourceFor(["// @noframes", "// @noframes"]),
    sourceFor(["// unrelated comment"]), sourceFor(["const code = 1"]),
  ]) assert.throws(() => parseUserScript(bad));
});

test("metadata sizes count UTF-8 source bytes and reject malformed Unicode and spoofing controls", () => {
  const prefix = sourceFor([], "");
  assert.equal(Buffer.byteLength(prefix + "x".repeat(MAX_USER_SCRIPT_BYTES - Buffer.byteLength(prefix))), MAX_USER_SCRIPT_BYTES);
  parseUserScript(prefix + "x".repeat(MAX_USER_SCRIPT_BYTES - Buffer.byteLength(prefix)));
  assert.throws(() => parseUserScript(prefix + "x".repeat(MAX_USER_SCRIPT_BYTES - Buffer.byteLength(prefix) + 1)));
  assert.throws(() => parseUserScript(prefix + "中".repeat(90000)));
  for (const invalid of [null, {}, Buffer.from(prefix), "", prefix + "\ud800", prefix + "\udc00"])
    assert.throws(() => parseUserScript(invalid));
  const before = sourceFor([], "").split("// ==/UserScript==")[0];
  const end = "// ==/UserScript==";
  const fill = MAX_USER_SCRIPT_METADATA_BYTES - Buffer.byteLength(before + end);
  parseUserScript(before + " ".repeat(fill) + end);
  assert.throws(() => parseUserScript(before + " ".repeat(fill + 1) + end));
  assert.throws(() => parseUserScript(" ".repeat(MAX_USER_SCRIPT_METADATA_BYTES) + "\n" + prefix));
  for (const control of ["\u0000", "\t", "\u007f", "\u0085", "\u202e", "\u2066"]) {
    assert.throws(() => parseUserScript(sourceFor([`// @description before${control}after`])));
    assert.throws(() => parseUserScript(sourceFor([`// @match https://example.org/before${control}after`])));
  }
  for (const [key, length] of [["name", 120], ["version", 64], ["description", 500], ["namespace", 200]]) {
    const source = key === "name" ? sourceFor().replace("Safe example", "x".repeat(length)) : sourceFor([`// @${key} ${"x".repeat(length)}`]);
    parseUserScript(source);
    assert.throws(() => parseUserScript(source.replace("x".repeat(length), "x".repeat(length + 1))));
  }
  assert.throws(() => parseUserScript(sourceFor().replace("@name Safe example", "@name   ")));
  assert.throws(() => parseUserScript(sourceFor(["// @version"])));
});

test("privileged, unsupported and unknown metadata are rejected rather than silently emulated", () => {
  for (const key of ["resource", "connect", "updateURL", "downloadURL", "include", "exclude",
    "author", "license", "homepageURL", "icon", "unwrap", "inject-into", "unknown"]) {
    assert.throws(() => parseUserScript(sourceFor([`// @${key} https://example.org/a`])), /不支持/);
  }
  for (const line of ["@grant GM_xmlhttpRequest", "@grant GM_notification", "@grant", "@grant none other", "@run-at",
    "@run-at DOMContentLoaded", "@noframes true"]) {
    assert.throws(() => parseUserScript(sourceFor([`// ${line}`])));
  }
  parseUserScript(sourceFor(["// @grant none", "// @run-at document-end", "// @noframes"]));
  assert.throws(() => parseUserScript(sourceFor(["// @grant none", "// @grant GM_addStyle"])));
  assert.throws(() => parseUserScript(sourceFor(["// @grant GM_addStyle", "// @grant GM_addStyle"])));
  const enhanced = parseUserScript(sourceFor([
    "// @grant GM_addStyle", "// @grant GM_getValue", "// @grant GM_registerMenuCommand",
    "// @run-at document-start",
  ]));
  assert.deepEqual(enhanced.grants, ["GM_addStyle", "GM_getValue", "GM_registerMenuCommand"]);
  assert.equal(enhanced.runAt, "document-start");
  parseUserScript(sourceFor(["// @run-at document-idle"]));
});

test("match pattern syntax is a small bounded HTTP(S) subset", () => {
  for (const bad of [
    "<all_urls>", "file:///*", "ftp://example.com/*", "HTTPS://example.com/*", "https://localhost/*",
    "https://example.com", "https://example.com:443/*", "https://user@example.com/*", "https://[::1]/*",
    "https://foo.*.com/*", "https://*example.com/*", "https://*.com/*", "https://ex_ample.com/*",
    "https://-example.com/*", "https://example-.com/*", "https://example.com./*", "https://.example.com/*",
    "https://例子.com/*", "https://exa%6dple.com/*", "https://example.com/path#fragment",
    "https://example.com/a b", "https://example.com/a\\b", `https://${"a".repeat(64)}.com/*`,
    `https://${Array(5).fill("a".repeat(60)).join(".")}/*`,
    "https://example.com/" + "a".repeat(512),
  ]) assert.throws(() => parseUserScript(sourceFor().replace("https://example.com/*", bad)), undefined, bad);
  const rule = "https://example.org/" + "x".repeat(512 - "https://example.org/".length);
  parseUserScript(sourceFor([`// @match ${rule}`]));
  parseUserScript(sourceFor(Array(63).fill("// @match *://*.EXAMPLE.ORG/*")));
  assert.throws(() => parseUserScript(sourceFor(Array(64).fill("// @match *://*.example.org/*"))));
  parseUserScript(sourceFor(Array(64).fill("// @exclude-match *://*/*")));
  assert.throws(() => parseUserScript(sourceFor(Array(65).fill("// @exclude-match *://*/*"))));
  assert.throws(() => parseUserScript(sourceFor().replace("// @match https://example.com/*\n", "")));
});

test("matching uses host boundaries, HTTP-only wildcards, pathname plus query and literal regex punctuation", () => {
  const script = parseUserScript(sourceFor().replace("https://example.com/*", "*://*.Example.COM/a*?x=[1]+(ok).$^|{}"));
  for (const host of ["example.com", "sub.example.com", "deep.sub.example.com"]) {
    assert.equal(matchesUserScript(script, `https://${host}/abc?x=[1]+(ok).$^|{}#ignored`), true);
    assert.equal(matchesUserScript(script, `http://${host}:8080/a?x=[1]+(ok).$^|{}`), true);
  }
  for (const url of ["https://notexample.com/abc?x=[1]+(ok).$^|{}", "https://example.com.evil.test/abc?x=[1]+(ok).$^|{}",
    "https://example.com/abc?x=1ok", "https://example.com/ABC?x=[1]+(ok).$^|{}", "ftp://example.com/abc?x=[1]+(ok).$^|{}"]) {
    assert.equal(matchesUserScript(script, url), false, url);
  }
  const excluded = parseUserScript(sourceFor(["// @exclude-match https://example.com/private*"]));
  assert.equal(matchesUserScript(excluded, "https://example.com/public#private"), true);
  assert.equal(matchesUserScript(excluded, "https://example.com/private?x=1"), false);
  const exact = parseUserScript(sourceFor().replace("https://example.com/*", "https://example.com/exact"));
  assert.equal(matchesUserScript(exact, "https://example.com/exact#fragment"), true);
  assert.equal(matchesUserScript(exact, "https://example.com/exact?query"), false);
  assert.equal(matchesUserScript({ matches: ["*://*/*", "bad"], excludeMatches: [] }, "https://example.com/"), false);
});

test("syntactic public destinations exclude credentials, app assets, private/reserved IPs and special schemes", () => {
  const all = parseUserScript(sourceFor().replace("https://example.com/*", "*://*/*"));
  const denied = ["mica://newtab", "about:blank", "file:///C:/private", "data:text/html,test", "devtools://devtools/", "javascript:alert(1)",
    "https://user:secret@example.com/", "https://localhost/", "https://a.localhost/", "https://node.local/",
    "https://node.internal/", "https://node.home/", "https://node.lan/", "https://node.localdomain/", "https://localhost./",
    "https://appassets.androidplatform.net/", "https://a.appassets.androidplatform.net/", "https://APPASSETS.ANDROIDPLATFORM.NET/",
    "https://127.0.0.1/", "http://2130706433/", "http://0x7f000001/", "http://0177.0.0.1/", "https://10.0.0.1/",
    "https://172.31.2.3/", "https://192.168.1.2/", "https://169.254.169.254/", "https://100.64.1.1/",
    "https://192.0.2.1/", "https://198.51.100.2/", "https://203.0.113.2/", "https://224.0.0.1/", "https://240.0.0.1/",
    "https://[::1]/", "https://[::ffff:127.0.0.1]/", "https://[fc00::1]/", "https://[fe80::1]/", "https://[2001:db8::1]/",
    "https://example.com./", "https://a..example.com/", "https://exa_mple.com/", "https://example.com/\nnext", "https://example.com\\path"];
  for (const url of denied) assert.equal(matchesUserScript(all, url), false, url);
  for (const url of ["https://1.1.1.1/", "https://[2606:4700:4700::1111]/", "http://example.com:8080/demo", "https://xn--fsqu00a.com/"])
    assert.equal(matchesUserScript(all, url), true, url);
  // DNS is intentionally not resolved: a syntactically public name can resolve privately.
  assert.equal(matchesUserScript(all, "https://private-resolving.example/"), true);
});

test("bounded wildcard matching handles adversarial repetitions without regex backtracking", () => {
  const pattern = "https://example.com/" + "*a".repeat(220) + "z";
  const script = parseUserScript(sourceFor().replace("https://example.com/*", pattern));
  assert.equal(matchesUserScript(script, "https://example.com/" + "a".repeat(7000)), false);
  assert.equal(matchesUserScript(script, "https://example.com/" + "a".repeat(7000) + "z"), true);
});

test("runner is main-world, once per document/id, and cannot leak a Node or runner closure", () => {
  const script = installed(sourceFor([], "window.runs++; window.apiTypes=[typeof require,typeof process,typeof mica,typeof key];"));
  const code = buildUserScriptInjection(script, "https://example.com/demo?x=1#part");
  const context = pageContext();
  assert.equal(vm.runInContext(code, context), "executed");
  assert.equal(context.runs, 1);
  assert.deepEqual(Array.from(context.apiTypes), ["undefined", "undefined", "undefined", "undefined"]);
  assert.equal(vm.runInContext(code, context), "skipped");
  assert.equal(context.runs, 1);
  assert.equal(Object.keys(context.document).some((key) => key.includes(script.id)), false);
  assert.equal(vm.runInContext(buildUserScriptInjection({ ...script, id: crypto.randomUUID() }, context.location.href), context), "executed");
  assert.equal(context.runs, 2);
  context.document = { readyState: "complete" };
  assert.equal(vm.runInContext(code, context), "executed");
  assert.equal(context.runs, 3);
});

test("runner fails closed for disabled/mismatched scripts, frames, navigation races and early documents", () => {
  const script = installed();
  const code = buildUserScriptInjection(script, "https://example.com/demo?x=1#part");
  for (const change of [
    (ctx) => { ctx.top = {}; },
    (ctx) => { ctx.location.href = "https://example.com/other"; },
    (ctx) => { ctx.location.href = "https://example.com/demo?x=1#different"; },
    (ctx) => { ctx.document.readyState = "loading"; },
    (ctx) => { ctx.document.readyState = "interactive"; },
  ]) {
    const context = pageContext(); change(context);
    assert.equal(vm.runInContext(code, context), "skipped");
    assert.equal(context.runs, 0);
  }
  assert.equal(buildUserScriptInjection({ ...script, enabled: false }, "https://example.com/"), "");
  assert.equal(buildUserScriptInjection(script, "https://other.example/"), "");
  assert.equal(buildUserScriptInjection(script, "https://127.0.0.1/"), "");
  for (const id of ["../../a", crypto.randomUUID().toUpperCase(), "12345678-1234-1234-1234-123456789abc", null])
    assert.throws(() => buildUserScriptInjection({ ...script, id }, "https://example.com/"), /UUID/);
});

test("malformed and throwing code cannot escape JSON runner boundaries or leak exception details", async () => {
  const context = pageContext();
  const bodies = [
    "throw new Error('PRIVATE_SOURCE_OR_URL');", "}); window.runs=999; (() => {", "const = broken;",
    "return Promise.reject(new Error('PRIVATE_ASYNC_DETAIL'));", "window.runs++; // trailing line comment",
    "window.runs++; /* </script> \\ \u2028 \u2029 */",
  ];
  for (const body of bodies) {
    const script = installed(sourceFor([], body));
    const code = buildUserScriptInjection(script, context.location.href);
    const result = vm.runInContext(code, context);
    assert.ok(["failed", "executed"].includes(result));
    assert.equal(vm.runInContext(code, context), "skipped");
    assert.equal(code.includes("</script>"), false);
  }
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(context.runs, 2);
});

function desktopHarness(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-userscript-main-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const app = new EventEmitter();
  app.getPath = () => dir;
  app.getVersion = () => "0.2.0";
  app.whenReady = () => ({ then() {} }); // Never launch Electron or start the real application.
  const dialog = { response: 0, confirmations: [], async showMessageBox(owner, options) {
    this.confirmations.push(options); return { response: this.response };
  } };
  const nativeTheme = new EventEmitter();
  nativeTheme.themeSource = "system";
  nativeTheme.shouldUseDarkColors = false;
  const Menu = { template: null, buildFromTemplate(template) { this.template = template; return template; }, setApplicationMenu() {} };
  const mainPath = path.resolve(__dirname, "../desktop/main.cjs");
  const desktopRequire = require("node:module").createRequire(mainPath);
  const context = {
    require(name) {
      if (name === "electron") return { app, dialog, nativeTheme, Menu, ipcMain: { handle() {}, on() {} } };
      if (name === "./downloads.cjs") return {};
      return desktopRequire(name);
    },
    __dirname: path.resolve(__dirname, "../desktop"),
    Buffer, TextDecoder, URL, console: { warn() {}, error() {}, log() {} },
    process: { argv: ["node", "test"], env: {}, pid: process.pid, platform: "win32", versions: {chrome:'145.0.0',electron:'45.8.2'} },
    setTimeout, clearTimeout,
  };
  vm.createContext(context);
  const main = fs.readFileSync(mainPath, "utf8");
  vm.runInContext(main + `\nglobalThis.mainTest = {
    dispatch, snapshot, loadUserScripts, saveUserScripts, createMicaMenu, developerShortcut, injectUserScripts,
    pageToolTarget, requestPageTool,
    loadUserScriptValues, saveUserScriptValues, flushUserScriptTab,
    setTabs(tabs) { state.tabs = tabs; state.activeId = tabs[0]?.id || ''; },
    setWindow(win) { mainWindow = win; },
    scripts() { return userScripts; },
    values() { return userScriptValues; },
    nonces() { return userScriptNonces; },
    commands() { return userScriptCommands; },
  };`, context);
  return { api: context.mainTest, dir, dialog, nativeTheme, Menu };
}

test("desktop actions use native cancel-default confirmation, default-off isolated storage and source-free snapshots", async (t) => {
  const { api, dir, dialog } = desktopHarness(t);
  const source = sourceFor();
  const preview = await api.dispatch("previewUserScript", { source });
  assert.deepEqual(Object.keys(preview).sort(), ["description", "excludeMatches", "grants", "matches", "name", "requires", "runAt", "version"]);
  assert.equal(await api.dispatch("installUserScript", { source }), null);
  assert.equal(api.snapshot().scripts.length, 0);
  assert.equal(fs.existsSync(path.join(dir, "userscripts.json")), false);
  dialog.response = 1;
  const script = await api.dispatch("installUserScript", { source });
  assert.equal(script.enabled, false);
  const options = dialog.confirmations[0];
  assert.equal(options.defaultId, 0);
  assert.equal(options.cancelId, 0);
  assert.match(options.detail, /读取、修改和发送/);
  assert.match(options.detail, /并非与网站隔离的沙箱/);
  assert.match(options.detail, /https:\/\/example\.com\/\*/);
  assert.match(options.detail, /不保证域名解析/);
  assert.equal(Object.hasOwn(api.snapshot().scripts[0], "source"), false);
  assert.equal(JSON.stringify(api.snapshot()).includes("window.runs"), false);
  const records = JSON.parse(fs.readFileSync(path.join(dir, "userscripts.json"), "utf8"));
  assert.deepEqual(Object.keys(records[0]).sort(), ["enabled", "id", "source"]);
  assert.equal(records[0].source, source);
  await assert.rejects(api.dispatch("setUserScriptEnabled", { id: script.id, enabled: "true" }), /布尔/);
  await api.dispatch("setUserScriptEnabled", { id: script.id, enabled: true });
  api.loadUserScripts();
  assert.equal(api.snapshot().scripts[0].enabled, true);
  await api.dispatch("removeUserScript", { id: script.id });
  assert.equal(api.snapshot().scripts.length, 0);
  await assert.rejects(api.dispatch("removeUserScript", { id: "../../browser.json" }), /ID/);
});

test("desktop storage revalidates every record, enforces quantity and preserves corrupt/oversize files", async (t) => {
  const { api, dir } = desktopHarness(t);
  const file = path.join(dir, "userscripts.json");
  const record = { id: crypto.randomUUID(), enabled: true, source: sourceFor() };
  api.saveUserScripts(Array.from({ length: 50 }, () => ({ ...record, id: crypto.randomUUID() })));
  assert.equal(api.snapshot().scripts.length, 50);
  await assert.rejects(api.dispatch("installUserScript", { source: sourceFor() }), /50/);
  for (const invalid of [
    "not JSON", JSON.stringify({}), JSON.stringify([{ ...record, source: "bad" }]),
    JSON.stringify([{ ...record, enabled: 1 }]), JSON.stringify([record, record]),
    JSON.stringify(Array.from({ length: 51 }, () => ({ ...record, id: crypto.randomUUID() }))),
    JSON.stringify([{ ...record, id: "../../arbitrary" }]),
  ]) {
    fs.writeFileSync(file, invalid);
    api.loadUserScripts();
    assert.equal(api.snapshot().scripts.length, 0);
    assert.equal(fs.readFileSync(file, "utf8"), invalid);
    assert.throws(() => api.saveUserScripts([]), /损坏|超限/);
  }
  fs.writeFileSync(file, Buffer.from([0xc0, 0xaf]));
  api.loadUserScripts();
  assert.equal(api.snapshot().scripts.length, 0);
  const fd = fs.openSync(file, "w");
  fs.ftruncateSync(fd, MAX_USER_SCRIPT_STORAGE_BYTES + 1);
  fs.closeSync(fd);
  api.loadUserScripts();
  assert.equal(api.snapshot().scripts.length, 0);
  assert.equal(fs.statSync(file).size, MAX_USER_SCRIPT_STORAGE_BYTES + 1);
  assert.throws(() => api.saveUserScripts([]), /损坏|超限/);
});

test("desktop developer mode and shortcuts can only inspect an active untrusted webpage", async (t) => {
  const { api, nativeTheme, Menu } = desktopHarness(t);
  let pageDevtools = false;
  let uiInspected = false;
  const wc = {
    isDestroyed: () => false, getURL: () => "https://example.com/",
    openDevTools: () => { pageDevtools = true; }, closeDevTools: () => { pageDevtools = false; },
    isDevToolsOpened: () => pageDevtools,
  };
  const trustedWc = { isDestroyed: () => false, send() {}, openDevTools() { uiInspected = true; } };
  api.setWindow({ isDestroyed: () => false, webContents: trustedWc, setBackgroundColor() {} });
  const tab = { id: "tab", url: "https://example.com/", view: { webContents: wc, setBackgroundColor() {} } };
  api.setTabs([tab]);
  await assert.rejects(api.dispatch("openDevTools"), /开发者模式/);
  let prevented = false;
  assert.equal(api.developerShortcut({ preventDefault() { prevented = true; } }, { key: "F12" }), true);
  assert.equal(prevented, true);
  assert.equal(pageDevtools, false);
  await api.dispatch("settings", { developerMode: true });
  await api.dispatch("openDevTools");
  assert.equal(pageDevtools, true);
  assert.equal(uiInspected, false);
  const menu = api.createMicaMenu();
  assert.equal(JSON.stringify(menu).includes("toggleDevTools"), false);
  assert.equal(Menu.template[4].submenu.at(-1).label, '当前网页开发者工具');
  assert.equal(Menu.template[4].submenu.at(-1).accelerator, 'CmdOrCtrl+Shift+I');
  await api.dispatch("settings", { developerMode: false, webDebugging: true });
  assert.equal(pageDevtools, false);
  assert.equal(api.snapshot().settings.webDebugging, false);
  await api.dispatch("settings", { developerMode: true });
  tab.url = "mica://newtab";
  await assert.rejects(api.dispatch("openDevTools"), /普通网页/);
  tab.url = "https://example.com/";
  tab.view.webContents = trustedWc;
  await assert.rejects(api.dispatch("openDevTools"), /普通网页/);
  tab.view.webContents = wc;
  for (const theme of ["dark", "light", "system"]) {
    await api.dispatch("settings", { theme });
    assert.equal(nativeTheme.themeSource, theme);
  }
});

test('native developer shortcuts confirm once, reject stale pages and never enable debugging on cancellation', async (t) => {
  const { api, dialog, dir } = desktopHarness(t);
  const url = 'https://feature.mica.example/demo?private=fixture';
  const inspections = [];
  const wc = { isDestroyed: () => false, getURL: () => url, isLoadingMainFrame: () => false,
    openDevTools: options => inspections.push(options.mode), inspectElement: (x, y) => inspections.push([x, y]),
    isDevToolsOpened: () => false };
  const tab = { id: 'fixture', url, documentRevision: 1, view: { webContents: wc, setBackgroundColor() {} } };
  api.setWindow({ isDestroyed: () => false, webContents: { isDestroyed: () => false, send() {} }, setBackgroundColor() {} });
  api.setTabs([tab]);
  const press = input => api.developerShortcut({ preventDefault() {} }, input);
  assert.equal(press({ key: 'u', shift: true, control: true }), false);
  assert.equal(press({ key: 'u', control: true, isComposing: true }), false);
  assert.equal(press({ key: 'i', shift: true, control: true, alt: true }), false);
  assert.equal(press({ key: 'F12', isAutoRepeat: true }), true);
  assert.equal(dialog.confirmations.length, 0);
  assert.equal(press({ key: 'F12' }), true);
  assert.equal(press({ key: 'i', shift: true, control: true }), true);
  await new Promise(resolve => setImmediate(resolve));
  assert.equal(dialog.confirmations.length, 1);
  const confirm = dialog.confirmations[0];
  assert.equal(confirm.defaultId, 0);
  assert.equal(confirm.cancelId, 0);
  assert.match(confirm.message, /feature\.mica\.example/);
  assert.doesNotMatch(JSON.stringify(confirm), /private=fixture/);
  assert.equal(api.snapshot().settings.developerMode, false);
  dialog.response = 1;
  const target = api.pageToolTarget();
  const changed = api.requestPageTool('inspect', target);
  tab.documentRevision++;
  await changed;
  assert.equal(api.snapshot().settings.developerMode, false);
  await api.requestPageTool('inspect', target);
  assert.equal(dialog.confirmations.length, 2);
  assert.deepEqual(inspections, []);
  await api.requestPageTool('inspect', api.pageToolTarget(), {x: 41, y: 55});
  assert.equal(api.snapshot().settings.developerMode, true);
  assert.equal(JSON.parse(fs.readFileSync(path.join(dir, 'browser.json'), 'utf8')).settings.developerMode, true);
  press({ key: 'I', shift: true, control: true });
  assert.deepEqual(inspections, ['detach', [41, 55], 'detach']);
  assert.equal(dialog.confirmations.length, 3);
  await api.dispatch('settings', { developerMode: false });
  for (const override of [{ isPrivate: true }, { error: 'offline' }, { url: 'mica://newtab' }, { url: url + '/changed' }]) {
    api.setTabs([{ ...tab, ...override }]);
    assert.equal(api.pageToolTarget(), null);
    assert.equal(press({ key: 'F12' }), true);
    assert.equal(press({ key: 'u', control: true }), true);
  }
  assert.equal(dialog.confirmations.length, 3);
  assert.equal(api.snapshot().settings.developerMode, false);
});

test("desktop injection skips home/error/private destinations, disabled scripts and changing documents", async (t) => {
  const { api } = desktopHarness(t);
  const script = installed();
  api.saveUserScripts([script]);
  const url = "https://example.com/demo?x=1#part";
  let current = url;
  let calls = 0;
  const frame = { async executeJavaScript(code) { calls++; assert.match(code, /window\.top/); return "executed"; } };
  const wc = { isDestroyed: () => false, isLoadingMainFrame: () => false, getURL: () => current, mainFrame: frame };
  const tab = { url, view: { webContents: wc } };
  await api.injectUserScripts(tab);
  assert.equal(calls, 1);
  tab.url = "mica://newtab";
  await api.injectUserScripts(tab);
  tab.url = url; tab.error = "failed";
  await api.injectUserScripts(tab);
  tab.error = ""; current = "https://127.0.0.1/";
  await api.injectUserScripts(tab);
  assert.equal(calls, 1);
  current = url;
  api.saveUserScripts([{ ...script, enabled: false }]);
  await api.injectUserScripts(tab);
  assert.equal(calls, 1);
});
