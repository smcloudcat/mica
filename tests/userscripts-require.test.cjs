const test = require("node:test");
const assert = require("node:assert/strict");
const vm = require("node:vm");
const crypto = require("node:crypto");
const fs = require("node:fs");
const path = require("node:path");
const os = require("node:os");
const { EventEmitter } = require("node:events");
const {
  parseUserScript, requireUrl, validateUserScriptRequires, combinedSource,
  buildUserScriptInjection, buildDocumentStartInjection, buildUserScriptStartHandler,
  MAX_USER_SCRIPT_REQUIRES, MAX_USER_SCRIPT_REQUIRE_BYTES, MAX_USER_SCRIPT_REQUIRES_TOTAL,
  MAX_USER_SCRIPT_REQUIRE_URL,
} = require("../shared/userscripts.cjs");

const DEP_URL = "https://cdn.example.org/lib/helper.js";
const DEP_BODY = "window.helper = (n) => n + 1;";
function sourceFor(lines = [], body = "window.runs = (window.runs || 0) + 1;") {
  return ["// ==UserScript==", "// @name Safe example", "// @match https://example.com/*", ...lines, "// ==/UserScript==", body].join("\n");
}
function dep(url = DEP_URL, body = DEP_BODY) {
  return { url, sha256: crypto.createHash("sha256").update(body, "utf8").digest("hex"), source: body };
}
function requireRecord(url = DEP_URL, body = DEP_BODY) {
  const parsed = parseUserScript(sourceFor([`// @require ${url}`]));
  return { ...parsed, id: crypto.randomUUID(), enabled: true, requireData: [dep(url, body)] };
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

test("@require accepts only unique bounded public HTTPS URLs without credentials or fragments", () => {
  assert.deepEqual([MAX_USER_SCRIPT_REQUIRES, MAX_USER_SCRIPT_REQUIRE_BYTES, MAX_USER_SCRIPT_REQUIRES_TOTAL, MAX_USER_SCRIPT_REQUIRE_URL],
    [6, 131072, 262144, 1024]);
  assert.equal(requireUrl(DEP_URL), DEP_URL);
  assert.equal(requireUrl("https://CDN.Example.ORG:443/lib/helper.js"), "https://cdn.example.org/lib/helper.js");
  for (const bad of [
    "", "http://cdn.example.org/lib.js", "https://user:pw@cdn.example.org/lib.js",
    "https://cdn.example.org/lib.js#frag", "https://localhost/lib.js", "https://a.internal/lib.js",
    "https://127.0.0.1/lib.js", "https://10.0.0.1/lib.js", "https://appassets.androidplatform.net/lib.js",
    "https://cdn.example.org/" + "a".repeat(1024), "https://cdn.example.org/a b.js",
  ]) assert.throws(() => requireUrl(bad), String(bad));

  const lines = Array.from({ length: 6 }, (_, i) => `// @require https://cdn.example.org/lib${i}.js`);
  assert.equal(parseUserScript(sourceFor(lines)).requires.length, 6);
  assert.throws(() => parseUserScript(sourceFor([...lines, "// @require https://cdn.example.org/lib6.js"])), /最多 6 条/);
  assert.throws(() => parseUserScript(sourceFor(["// @require " + DEP_URL, "// @require " + DEP_URL])), /不能重复/);
});

test("stored dependencies are checksum-verified, bounded and prepended before the main script", () => {
  const script = requireRecord();
  const entries = validateUserScriptRequires(script, script.requireData);
  assert.deepEqual(entries, [dep()]);
  assert.equal(combinedSource(script, script.requireData), `${DEP_BODY}\n;\n${script.source}`);

  for (const bad of [
    [dep("https://cdn.example.org/other.js")],
    [{ ...dep(), source: DEP_BODY + "/* tampered */" }],
    [{ ...dep(), sha256: "bad" }],
    [{ ...dep(), source: "\uD800" }],
    [dep(DEP_URL, "a".repeat(MAX_USER_SCRIPT_REQUIRE_BYTES + 1))],
    [dep(DEP_URL, "a".repeat(MAX_USER_SCRIPT_REQUIRE_BYTES)),
      dep("https://cdn.example.org/b.js", "b".repeat(MAX_USER_SCRIPT_REQUIRE_BYTES)),
      dep("https://cdn.example.org/c.js", "c")],
    undefined, [],
  ]) assert.throws(() => validateUserScriptRequires(script, bad));
  assert.deepEqual(validateUserScriptRequires(parseUserScript(sourceFor()), undefined), []);
  assert.throws(() => validateUserScriptRequires(parseUserScript(sourceFor()), [dep()]));

  const url = "https://example.com/demo?x=1#part";
  const code = buildUserScriptInjection(script, url, { nonce: crypto.randomUUID() });
  const context = pageContext(url);
  assert.equal(vm.runInContext(code, context), "executed");
  assert.equal(context.helper(1), 2);
  assert.equal(context.runs, 1);

  const startScript = requireRecord(DEP_URL, DEP_BODY);
  startScript.source = startScript.source.replace("// @match https://example.com/*", "// @match https://example.com/*\n// @run-at document-start");
  const start = buildDocumentStartInjection([startScript], url,
    { nonces: new Map([[startScript.id, crypto.randomUUID()]]), values: new Map() });
  const early = pageContext(url, "loading");
  assert.equal(vm.runInContext(start, early), "executed");
  assert.equal(early.helper(1), 2);
  const handler = buildUserScriptStartHandler(startScript, { nonce: crypto.randomUUID() });
  const handled = pageContext(url, "loading");
  assert.equal(vm.runInContext(handler, handled), "executed");
  assert.equal(handled.helper(1), 2);

  // Combined source must fit the runtime's 600 KiB ceiling (256 KiB script + 256 KiB requires + separators).
  const bigScript = requireRecord(DEP_URL, "/*" + "x".repeat(MAX_USER_SCRIPT_REQUIRE_BYTES - 4) + "*/");
  const bigCode = buildUserScriptInjection(bigScript, url, { nonce: crypto.randomUUID() });
  assert.ok(bigCode.length > 0);
  assert.equal(vm.runInContext(bigCode, pageContext(url)), "executed");
});

function desktopHarness(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-require-test-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const app = new EventEmitter();
  app.getPath = () => dir;
  app.getVersion = () => "0.2.0";
  app.whenReady = () => ({ then() {} });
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
    Buffer, TextDecoder, URL, AbortController, console: { warn() {}, error() {}, log() {} },
    process: { argv: ["node", "test"], env: {}, pid: process.pid, platform: "win32", versions: {chrome:'145.0.0',electron:'45.8.2'} },
    setTimeout, clearTimeout,
  };
  vm.createContext(context);
  const main = fs.readFileSync(mainPath, "utf8");
  vm.runInContext(main + `\nglobalThis.mainTest = {
    dispatch, snapshot, loadUserScripts, saveUserScripts, injectUserScripts,
    setPartition(value) { partition = value; },
    scripts() { return userScripts; },
  };`, context);
  return { api: context.mainTest, dir, dialog };
}

function mockFetch(handler) {
  const calls = [];
  return {
    calls,
    async fetch(url, options) {
      calls.push({ url, options });
      return handler(url, options);
    },
  };
}
function fetchResponse(body, overrides = {}) {
  const bytes = Buffer.from(body, "utf8");
  let index = 0;
  return {
    ok: overrides.ok ?? true,
    status: overrides.status ?? 200,
    url: overrides.url ?? DEP_URL,
    headers: new Map([
      ["content-type", "application/javascript"],
      ["content-length", String(bytes.length)],
      ...Object.entries(overrides.headers || {}),
    ]),
    body: {
      getReader() {
        return {
          async read() {
            if (index >= bytes.length) return { done: true };
            const slice = bytes.subarray(index, index + 4096);
            index += slice.length;
            return { done: false, value: slice };
          },
          async cancel() {},
        };
      },
    },
  };
}

test("desktop @require downloads only on confirmation, verifies response and stores dependencies locally", async (t) => {
  const { api, dir, dialog } = desktopHarness(t);
  const partition = mockFetch(() => fetchResponse(DEP_BODY));
  api.setPartition(partition);
  const source = sourceFor([`// @require ${DEP_URL}`], "window.main = window.helper(1);");
  assert.deepEqual([...(await api.dispatch("previewUserScript", { source })).requires], [DEP_URL]);

  // Cancel: no network access and no installation.
  dialog.response = 0;
  assert.equal(await api.dispatch("installUserScript", { source }), null);
  assert.equal(partition.calls.length, 0);
  assert.equal(api.scripts().length, 0);

  dialog.response = 1;
  const script = await api.dispatch("installUserScript", { source });
  assert.equal(partition.calls.length, 1);
  assert.equal(partition.calls[0].url, DEP_URL);
  assert.equal(script.enabled, false);
  assert.deepEqual([...script.requires], [DEP_URL]);
  assert.match(dialog.confirmations.at(-1).detail, /确认后将立即下载并保存以下依赖脚本/);
  assert.match(dialog.confirmations.at(-1).detail, new RegExp(DEP_URL.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")));
  assert.equal(api.snapshot().scripts[0].requires[0], DEP_URL);
  assert.equal(JSON.stringify(api.snapshot()).includes("window.helper"), false);
  const records = JSON.parse(fs.readFileSync(path.join(dir, "userscripts.json"), "utf8"));
  assert.deepEqual(Object.keys(records[0]).sort(), ["enabled", "id", "requires", "source"]);
  assert.deepEqual(records[0].requires, [dep()]);
  api.loadUserScripts();
  assert.equal(api.scripts().length, 1);
  assert.equal(api.scripts()[0].requireData[0].source, DEP_BODY);

  await api.dispatch("setUserScriptEnabled", { id: script.id, enabled: true });
  const tab = { id: "tab-require", url: "https://example.com/demo", isPrivate: false, view: null };
  let executed = "";
  tab.view = { webContents: { isDestroyed: () => false, isLoadingMainFrame: () => false, getURL: () => tab.url,
    mainFrame: { async executeJavaScript(code) { executed = code; return "executed"; } } } };
  await api.injectUserScripts(tab);
  const context = pageContext(tab.url);
  assert.equal(vm.runInContext(executed, context), "executed");
  assert.equal(context.helper(1), 2);
  assert.equal(context.main, 2);
  assert.equal(partition.calls.length, 1, "runtime must never re-fetch dependencies");
});

test("desktop @require rejects unsafe, oversized, non-UTF8 or redirected responses", async (t) => {
  const cases = [
    [fetchResponse("<!doctype html><html></html>", { headers: { "content-type": "text/html" } }), /返回了网页/],
    [fetchResponse(DEP_BODY, { url: "http://cdn.example.org/lib.js" }), /重定向到不安全/],
    [fetchResponse(DEP_BODY, { url: "https://127.0.0.1/lib.js" }), /重定向到不安全/],
    [fetchResponse("a".repeat(MAX_USER_SCRIPT_REQUIRE_BYTES + 1)), /128 KiB/],
    [fetchResponse("", { status: 404, ok: false }), /HTTP 404/],
  ];
  for (const [response, pattern] of cases) {
    const { api, dialog } = desktopHarness(t);
    api.setPartition(mockFetch(() => response));
    dialog.response = 1;
    const body = pattern && String(pattern).includes("128 KiB")
      ? "a".repeat(200)
      : "window.main = 1;";
    const source = sourceFor([`// @require ${DEP_URL}`], body);
    if (pattern) await assert.rejects(api.dispatch("installUserScript", { source }), pattern);
    else await assert.rejects(api.dispatch("installUserScript", { source }));
    assert.equal(api.scripts().length, 0);
  }
  // Total size cap across two dependencies.
  const { api, dialog } = desktopHarness(t);
  api.setPartition(mockFetch((url) => fetchResponse("a".repeat(100000), { url })));
  dialog.response = 1;
  const source = sourceFor([
    "// @require https://cdn.example.org/a.js",
    "// @require https://cdn.example.org/b.js",
    "// @require https://cdn.example.org/c.js",
  ]);
  await assert.rejects(api.dispatch("installUserScript", { source }), /256 KiB/);
  assert.equal(api.scripts().length, 0);

  // Invalid UTF-8 bytes.
  const bad = desktopHarness(t);
  bad.api.setPartition(mockFetch(() => ({
    ok: true, status: 200, url: DEP_URL,
    headers: new Map([["content-type", "application/javascript"], ["content-length", "2"]]),
    body: { getReader() { let sent = false; return { async read() {
      if (sent) return { done: true };
      sent = true; return { done: false, value: Buffer.from([0xff, 0xfe]) };
    }, async cancel() {} }; } },
  })));
  bad.dialog.response = 1;
  await assert.rejects(bad.api.dispatch("installUserScript", { source: sourceFor([`// @require ${DEP_URL}`]) }), /UTF-8/);
});

test("desktop @require store fails closed on tampered dependency hashes without overwriting the file", async (t) => {
  const { api, dir } = desktopHarness(t);
  const source = sourceFor([`// @require ${DEP_URL}`], "window.main = 1;");
  const script = { ...parseUserScript(source), id: crypto.randomUUID(), enabled: false, requireData: [dep()] };
  api.saveUserScripts([script]);
  const file = path.join(dir, "userscripts.json");
  const original = fs.readFileSync(file, "utf8");
  fs.writeFileSync(file, original.replace(DEP_BODY, "window.helper=evil;"));
  api.loadUserScripts();
  assert.equal(api.scripts().length, 0);
  assert.equal(fs.readFileSync(file, "utf8"), original.replace(DEP_BODY, "window.helper=evil;"));
  await assert.rejects(api.dispatch("installUserScript", { source }), /存储未通过校验/);
});
