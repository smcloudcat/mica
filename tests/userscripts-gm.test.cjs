const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { EventEmitter } = require("node:events");
const {
  parseUserScript, buildUserScriptInjection, buildDocumentStartInjection,
  buildUserScriptStartHandler, buildRuntimePoll, buildRuntimeInvoke, parsePollResult,
  applyScriptValueChanges, validateUserScriptValueRecords,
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
function gmContext(url = "https://example.com/demo", readyState = "complete") {
  const context = pageContext(url, readyState);
  const head = { children: [], appendChild(node) { this.children.push(node); return node; } };
  context.document.head = head;
  context.document.documentElement = { appendChild() {} };
  context.document.createElement = (tag) => ({
    tagName: String(tag).toUpperCase(),
    attributes: {},
    setAttribute(name, value) { this.attributes[name] = String(value); },
    textContent: "",
  });
  context.document.addEventListener = () => {};
  context.head = head;
  return context;
}
function desktopHarness(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-userscript-gm-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const app = new EventEmitter();
  app.getPath = () => dir;
  app.getVersion = () => "0.2.0";
  app.whenReady = () => ({ then() {} });
  const dialog = { response: 0, confirmations: [], async showMessageBox(owner, options) { this.confirmations.push(options); return { response: this.response }; } };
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

test("GM helpers are granted explicitly, clone values and report bounded pending writes", () => {
  const body = `
    window.types = [typeof GM_getValue, typeof GM_setValue, typeof GM_deleteValue, typeof GM_addStyle, typeof GM_addElement, typeof GM_registerMenuCommand];
    window.attempt = function (fn) { try { fn(); return "ok"; } catch (e) { return e instanceof Error ? "err" : "bad"; } };
    window.seed = GM_getValue("seed", null);
    GM_setValue("a", { n: 1, list: [1, 2] });
    window.got = GM_getValue("a", null);
    const copy = GM_getValue("a"); copy.n = 99;
    window.still = GM_getValue("a").n;
    window.fallback = GM_getValue("missing", "default");
    GM_deleteValue("missing");
    GM_deleteValue("a");
    window.afterDelete = GM_getValue("a", "gone");
    GM_setValue("a", { n: 2 });
    const style = GM_addStyle("body{color:red}");
    window.styleInfo = style.tagName + ":" + style.textContent;
    const el = GM_addElement("div", { id: "x", "data-n": 3, hidden: true });
    window.elInfo = el.tagName + ":" + el.attributes.id + ":" + el.attributes["data-n"] + ":" + el.attributes.hidden;
    const parent = { appendChild(node) { this.received = node; return node; } };
    GM_addElement(parent, "span", { title: "t" });
    window.parentInfo = parent.received.tagName + ":" + parent.received.attributes.title;
    window.cmd = GM_registerMenuCommand(" 打开面板 ", () => { window.clicked = (window.clicked || 0) + 1; }, "o");
    window.errors = [
      attempt(() => GM_setValue("", 1)),
      attempt(() => GM_setValue("k", undefined)),
      attempt(() => GM_setValue("k", () => 1)),
      attempt(() => GM_setValue("k", "x".repeat(262145))),
      attempt(() => GM_getValue(1)),
      attempt(() => GM_deleteValue("x".repeat(129))),
      attempt(() => GM_addStyle(123)),
      attempt(() => GM_addStyle("x".repeat(65537))),
      attempt(() => GM_addElement("bad tag", {})),
      attempt(() => GM_addElement("div", { onclick: "alert(1)" })),
      attempt(() => GM_addElement("div", { id: {} })),
      attempt(() => GM_addElement("div", "nope")),
      attempt(() => GM_registerMenuCommand("", () => {})),
      attempt(() => GM_registerMenuCommand("x", "not a function")),
      attempt(() => GM_registerMenuCommand("x", () => {}, "x".repeat(33))),
    ];
  `;
  const source = sourceFor(SUPPORTED_GRANTS.map((grant) => `// @grant ${grant}`), body);
  const script = installed(source);
  const nonce = crypto.randomUUID();
  const code = buildUserScriptInjection(script, "https://example.com/demo", {
    nonce, values: [["seed", { s: 1 }]],
  });
  const context = gmContext();
  assert.equal(vm.runInContext(code, context), "executed");
  assert.deepEqual(Array.from(context.types), Array(6).fill("function"));
  assert.deepEqual(JSON.parse(JSON.stringify(context.seed)), { s: 1 });
  assert.deepEqual(JSON.parse(JSON.stringify(context.got)), { n: 1, list: [1, 2] });
  assert.equal(context.still, 1);
  assert.equal(context.fallback, "default");
  assert.equal(context.afterDelete, "gone");
  assert.equal(context.styleInfo, "STYLE:body{color:red}");
  assert.equal(context.elInfo, "DIV:x:3:true");
  assert.equal(context.parentInfo, "SPAN:t");
  assert.equal(context.cmd, "c1");
  assert.deepEqual(Array.from(context.errors), Array(15).fill("err"));
  assert.equal(context.head.children.length, 2);
  const pollCode = buildRuntimePoll([nonce]);
  const raw = vm.runInContext(pollCode, context);
  const outer = JSON.parse(raw);
  assert.equal(outer.length, 1);
  assert.equal(outer[0][0], nonce);
  const poll = parsePollResult(outer[0][1]);
  assert.deepEqual(poll.sets, [["a", { n: 2 }]]);
  assert.deepEqual(poll.deletes, []);
  assert.deepEqual(poll.commands, [{ id: "c1", caption: "打开面板" }]);
  assert.equal(poll.hasCommands, true);
  assert.equal(vm.runInContext(pollCode, context), "[]");
  assert.equal(vm.runInContext(buildRuntimeInvoke(nonce, "c1"), context), true);
  assert.equal(context.clicked, 1);
  assert.equal(vm.runInContext(buildRuntimeInvoke(nonce, "c2"), context), false);

  const ungranted = installed(sourceFor([], "window.types=[typeof GM_getValue,typeof GM_setValue,typeof GM_addStyle,typeof GM_registerMenuCommand];"));
  const plain = gmContext();
  assert.equal(vm.runInContext(buildUserScriptInjection(ungranted, "https://example.com/demo"), plain), "executed");
  assert.deepEqual(Array.from(plain.types), Array(4).fill("undefined"));
  const partial = installed(sourceFor(["// @grant GM_addStyle"], "window.types=[typeof GM_getValue,typeof GM_addStyle];"));
  const half = gmContext();
  assert.equal(vm.runInContext(buildUserScriptInjection(partial, "https://example.com/demo"), half), "executed");
  assert.deepEqual(Array.from(half.types), ["undefined", "function"]);
});

test("document-start injection runs at loading state, matches patterns and never duplicates", () => {
  const source = sourceFor([
    "// @run-at document-start", "// @grant GM_addStyle", "// @grant GM_setValue",
  ], `
    window.early = location.href;
    GM_addStyle("p{color:blue}");
    GM_setValue("early", true);
  `);
  const script = installed(source);
  const nonce = crypto.randomUUID();
  const url = "https://example.com/early?x=1";
  const code = buildDocumentStartInjection([script, installed(sourceFor([], "window.late=1;"))], url, {
    nonces: new Map([[script.id, nonce]]), values: new Map([[script.id, [["seed", 1]]]]),
  });
  assert.ok(code);
  const context = pageContext(url, "loading");
  context.document.documentElement = null; context.document.head = null;
  const listeners = [];
  context.document.addEventListener = (type, fn) => { listeners.push(fn); };
  context.document.createElement = (tag) => ({ tagName: String(tag).toUpperCase(), textContent: "", setAttribute() {} });
  assert.equal(vm.runInContext(code, context), "executed");
  assert.equal(context.early, url);
  assert.equal(context.late, undefined);
  const raw = vm.runInContext(buildRuntimePoll([nonce]), context);
  assert.deepEqual(parsePollResult(JSON.parse(raw)[0][1]).sets, [["early", true]]);
  const appended = [];
  context.document.head = { appendChild(node) { appended.push(node); return node; } };
  for (const fn of listeners) fn();
  assert.equal(appended.length, 1);
  assert.equal(appended[0].tagName, "STYLE");
  assert.equal(vm.runInContext(code, pageContext(url, "complete")), "skipped");
  assert.equal(vm.runInContext(code, pageContext("https://example.com/other", "loading")), "skipped");
  assert.equal(vm.runInContext(buildUserScriptInjection(script, url, { nonce }), context), "skipped");
  const handler = buildUserScriptStartHandler(script, { nonce: crypto.randomUUID() });
  const startContext = (target, state) => {
    const ctx = pageContext(target, state);
    ctx.document.createElement = (tag) => ({ tagName: String(tag).toUpperCase(), textContent: "", setAttribute() {} });
    ctx.document.addEventListener = () => {};
    return ctx;
  };
  assert.equal(vm.runInContext(handler, startContext("https://example.com/early", "loading")), "executed");
  assert.equal(vm.runInContext(handler, startContext("https://other.example/early", "loading")), "skipped");
  assert.equal(vm.runInContext(handler, startContext("https://example.com/early", "complete")), "skipped");
  const frame = startContext("https://example.com/early", "loading"); frame.top = {};
  assert.equal(vm.runInContext(handler, frame), "skipped");
  assert.equal(buildDocumentStartInjection([installed()], url), "");
  assert.equal(buildUserScriptStartHandler(installed(), { nonce: crypto.randomUUID() }), "");
});

test("script storage helpers enforce key, size, count and poll protocol bounds", () => {
  assert.deepEqual([MAX_USER_SCRIPT_VALUE_BYTES, MAX_USER_SCRIPT_VALUES_BYTES, MAX_USER_SCRIPT_VALUE_KEYS,
    MAX_USER_SCRIPT_VALUE_KEY_LENGTH, SUPPORTED_GRANTS.length], [262144, 8388608, 256, 128, 6]);
  const id = crypto.randomUUID();
  const records = validateUserScriptValueRecords([{ id, values: [["a", 1], ["b", { x: [true, null] }]] }]);
  assert.equal(records[0].values.length, 2);
  for (const bad of [null, {}, [{ id: "bad", values: [] }], [{ id: crypto.randomUUID(), values: "x" }],
    [{ id: crypto.randomUUID(), values: [["", 1]] }], [{ id: crypto.randomUUID(), values: [["a", 1], ["a", 2]] }],
    [{ id: crypto.randomUUID(), values: [["a", "x".repeat(MAX_USER_SCRIPT_VALUE_BYTES)]] }],
    [{ id: crypto.randomUUID(), values: Array.from({ length: 257 }, (_, i) => ["k" + i, i]) }]]) {
    assert.throws(() => validateUserScriptValueRecords(bad));
  }
  const poll = parsePollResult(JSON.stringify({ v: [["a", 1]], d: ["b"], c: [["c1", " 运行 "]] }));
  assert.deepEqual(poll, { sets: [["a", 1]], deletes: ["b"], commands: [{ id: "c1", caption: "运行" }], hasCommands: true });
  for (const bad of ["", "[]", "{}", "{\"x\":1}", "{\"v\":\"a\"}", "{\"v\":[[\"\",1]]}", "{\"d\":[1]}",
    "{\"c\":[[\"x1\",\"a\"]]}", "{\"c\":[[\"c1\",\"\"]]}", "{\"c\":[[\"c1\",\"a\"],[\"c1\",\"b\"]]}"])
    assert.throws(() => parsePollResult(bad));
  let applied = applyScriptValueChanges(new Map([["b", 2]]), poll);
  assert.equal(applied.changed, true);
  assert.deepEqual([...applied.values.entries()], [["a", 1]]);
  applied = applyScriptValueChanges(applied.values, { sets: [["a", 1]], deletes: [] });
  assert.equal(applied.changed, false);
  const big = "x".repeat(200000);
  applied = applyScriptValueChanges(new Map(), { sets: [["a", big], ["b", big], ["c", 1]], deletes: [] });
  assert.deepEqual([...applied.values.keys()], ["a", "c"]);
  const many = new Map();
  for (let i = 0; i < 256; i++) many.set("k" + i, i);
  applied = applyScriptValueChanges(many, { sets: [["overflow", 1], ["k0", 2]], deletes: [] });
  assert.equal(applied.values.has("overflow"), false);
  assert.equal(applied.values.get("k0"), 2);
  assert.throws(() => buildRuntimeInvoke("bad", "c1"));
  assert.throws(() => buildRuntimeInvoke(crypto.randomUUID(), "bad"));
});

test("desktop values persist through poll, drive menu commands and are cleared on removal", async (t) => {
  const { api, dir } = desktopHarness(t);
  const source = sourceFor([
    "// @grant GM_getValue", "// @grant GM_setValue", "// @grant GM_registerMenuCommand", "// @run-at document-end",
  ], "window.ran=1;");
  const script = { ...parseUserScript(source), id: crypto.randomUUID(), enabled: true };
  api.saveUserScripts([script]);
  const url = "https://example.com/demo?x=1";
  const tab = { id: "tab-values", url, documentRevision: 3, isPrivate: false, view: null };
  let invokeCode = "";
  const frame = {
    async executeJavaScript(code) {
      if (code.includes("const pairs=")) {
        const nonce = api.nonces().get(tab.id).get(script.id);
        return JSON.stringify([[nonce, JSON.stringify({ v: [["count", 3]], c: [["c1", "打开面板"]] })]]);
      }
      if (code.includes("f('invoke'")) { invokeCode = code; return true; }
      return "executed";
    },
  };
  const wc = { isDestroyed: () => false, isLoadingMainFrame: () => false, getURL: () => url, mainFrame: frame };
  tab.view = { webContents: wc };
  api.setTabs([tab]);
  await api.injectUserScripts(tab);
  await new Promise((resolve) => setTimeout(resolve, 30));
  assert.equal(api.values().get(script.id).get("count"), 3);
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, "userscript-values.json"), "utf8")),
    [{ id: script.id, values: [["count", 3]] }]);
  const commands = JSON.parse(JSON.stringify(api.snapshot().tabs[0].scriptCommands));
  assert.deepEqual(commands, [{ id: `${script.id}:c1`, caption: "打开面板" }]);
  const viewportRevision = api.snapshot().viewportRevision;
  const result = await api.dispatch("runUserScriptCommand", {
    tabId: tab.id, expectedUrl: url, viewportRevision, documentRevision: 3, commandId: `${script.id}:c1`,
  });
  assert.equal(result, true);
  assert.match(invokeCode, /f\('invoke',"c1"\)/);
  await assert.rejects(api.dispatch("runUserScriptCommand", {
    tabId: tab.id, expectedUrl: url, viewportRevision, documentRevision: 3, commandId: "bad",
  }), /命令无效/);
  await api.dispatch("setUserScriptEnabled", { id: script.id, enabled: false });
  assert.equal(api.nonces().get(tab.id)?.has(script.id) || false, false);
  assert.equal(api.snapshot().tabs[0].scriptCommands.length, 0);
  await api.dispatch("setUserScriptEnabled", { id: script.id, enabled: true });
  await api.dispatch("removeUserScript", { id: script.id });
  assert.equal(api.values().has(script.id), false);
  assert.deepEqual(JSON.parse(fs.readFileSync(path.join(dir, "userscript-values.json"), "utf8")), []);
});

test("desktop values file fails closed without overwriting corrupt or oversized data", (t) => {
  const { api, dir } = desktopHarness(t);
  const file = path.join(dir, "userscript-values.json");
  const script = { ...parseUserScript(sourceFor()), id: crypto.randomUUID(), enabled: true };
  api.saveUserScripts([script]);
  for (const bad of ["not json", "{}", JSON.stringify([{ id: "bad", values: [] }]),
    JSON.stringify([{ id: script.id, values: [["a", 1], ["a", 2]] }])]) {
    fs.writeFileSync(file, bad);
    api.loadUserScriptValues();
    assert.equal(api.values().size, 0);
    assert.equal(fs.readFileSync(file, "utf8"), bad);
    assert.throws(() => api.saveUserScriptValues(), /损坏|超限|暂停/);
  }
  fs.writeFileSync(file, "[]");
  api.loadUserScriptValues();
  const fd = fs.openSync(file, "w");
  fs.ftruncateSync(fd, MAX_USER_SCRIPT_VALUES_BYTES + 1);
  fs.closeSync(fd);
  api.loadUserScriptValues();
  assert.equal(api.values().size, 0);
  assert.equal(fs.statSync(file).size, MAX_USER_SCRIPT_VALUES_BYTES + 1);
  assert.throws(() => api.saveUserScriptValues(), /损坏|超限|暂停/);
});
