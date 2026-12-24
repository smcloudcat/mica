const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("node:fs");
const os = require("node:os");
const path = require("node:path");
const { EventEmitter } = require("node:events");
const { savePage, copyScreenshot, bounds } = require("../desktop/page-save.cjs");

function tempDir(t) {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-page-save-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  return dir;
}

function pngBuffer(width, height) {
  const data = Buffer.alloc(33);
  Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]).copy(data, 0);
  data.writeUInt32BE(13, 8);
  data.write("IHDR", 12, "ascii");
  data.writeUInt32BE(width, 16);
  data.writeUInt32BE(height, 20);
  return data;
}

function fakeDebugger({ metrics = { cssContentSize: { width: 400, height: 1200 } }, shot } = {}) {
  const d = new EventEmitter();
  d.attached = false;
  d.attachCalls = 0;
  d.detachCalls = 0;
  d.commands = [];
  d.isAttached = () => d.attached;
  d.attach = () => {
    d.attachCalls += 1;
    d.attached = true;
  };
  d.detach = () => {
    d.detachCalls += 1;
    d.attached = false;
  };
  d.sendCommand = async (method, params) => {
    d.commands.push({ method, params });
    if (method === "Page.getLayoutMetrics") return typeof metrics === "function" ? metrics() : metrics;
    if (method === "Page.captureScreenshot")
      return typeof shot === "function" ? shot(params, d) : shot ?? { data: pngBuffer(400, 1200).toString("base64") };
    throw new Error("unexpected " + method);
  };
  return d;
}

function fakeWc({ debugger: dbg, pdf, pdfError, devtools = false } = {}) {
  const wc = {
    destroyed: false,
    pdfOptions: null,
    isDevToolsOpened: () => devtools,
    isDestroyed: () => wc.destroyed,
    async printToPDF(options) {
      wc.pdfOptions = options;
      if (pdfError) throw pdfError;
      return pdf ?? Buffer.from("%PDF-1.7\npage");
    },
    debugger: dbg ?? fakeDebugger(),
  };
  return wc;
}

function dialogReturning(choice, calls = []) {
  return {
    async showSaveDialog(win, options) {
      calls.push({ win, options });
      return typeof choice === "function" ? choice() : choice;
    },
  };
}

const leftoverTemps = (dir) => fs.readdirSync(dir).filter((name) => name.startsWith(".mica-"));

test("long screenshot bounds enforce side, pixel and numeric limits", () => {
  assert.deepEqual(bounds({ width: 390.2, height: 1200.1 }), { x: 0, y: 0, width: 391, height: 1201, scale: 1 });
  assert.deepEqual(bounds({ width: 4000, height: 6000 }), { x: 0, y: 0, width: 4000, height: 6000, scale: 1 });
  assert.deepEqual(bounds({ width: 8192, height: 2929 }), { x: 0, y: 0, width: 8192, height: 2929, scale: 1 });
  for (const bad of [
    null,
    undefined,
    {},
    { width: 0, height: 10 },
    { width: 10, height: 0 },
    { width: 8193, height: 10 },
    { width: 10, height: 30001 },
    { width: 6000, height: 5000 },
    { width: 8192, height: 3000 },
    { width: NaN, height: 10 },
    { width: Infinity, height: 10 },
  ])
    assert.throws(() => bounds(bad), /太长或过宽/, JSON.stringify(bad));
});

test("saving a page as PDF prints with background, verifies the header and writes atomically", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "page.pdf");
  const calls = [];
  const win = {};
  const wc = fakeWc({ pdf: Buffer.from("%PDF-1.7\ncontent") });
  const ok = await savePage(wc, win, dialogReturning({ canceled: false, filePath: target }, calls), "pdf", () => true);
  assert.equal(ok, true);
  assert.equal(fs.readFileSync(target, "utf8"), "%PDF-1.7\ncontent");
  assert.deepEqual(leftoverTemps(dir), []);
  assert.deepEqual(wc.pdfOptions, { printBackground: true, pageSize: "A4" });
  assert.equal(calls.length, 1);
  assert.equal(calls[0].win, win);
  assert.equal(calls[0].options.title, "保存网页 PDF");
  assert.equal(calls[0].options.filters[0].extensions[0], "pdf");
  assert.match(calls[0].options.defaultPath, /^Mica-\d+\.pdf$/);
  assert.ok(calls[0].options.properties.includes("showOverwriteConfirmation"));
});

test("saving a page as PNG captures the full layout through the attached debugger and detaches", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "page.png");
  const dbg = fakeDebugger();
  const wc = fakeWc({ debugger: dbg });
  const ok = await savePage(wc, {}, dialogReturning({ canceled: false, filePath: target }), "png", () => true);
  assert.equal(ok, true);
  assert.equal(fs.readFileSync(target).compare(pngBuffer(400, 1200)), 0);
  assert.deepEqual(leftoverTemps(dir), []);
  assert.equal(dbg.attachCalls, 1);
  assert.equal(dbg.detachCalls, 1);
  assert.equal(dbg.attached, false);
  assert.deepEqual(dbg.commands.map((c) => c.method), ["Page.getLayoutMetrics", "Page.captureScreenshot"]);
  assert.deepEqual(dbg.commands[1].params, {
    format: "png",
    fromSurface: true,
    captureBeyondViewport: true,
    clip: { x: 0, y: 0, width: 400, height: 1200, scale: 1 },
  });
});

test("cancelled saves return false and release the window for the next save", async (t) => {
  const dir = tempDir(t);
  const win = {};
  const wc = fakeWc();
  assert.equal(await savePage(wc, win, dialogReturning({ canceled: true }), "pdf", () => true), false);
  assert.equal(await savePage(wc, win, dialogReturning({ canceled: false, filePath: "" }), "pdf", () => true), false);
  assert.equal(fs.readdirSync(dir).length, 0);
  const target = path.join(dir, "next.pdf");
  assert.equal(await savePage(wc, win, dialogReturning({ canceled: false, filePath: target }), "pdf", () => true), true);
  assert.ok(fs.existsSync(target));
});

test("save rejects invalid formats, stale pages, mismatched extensions and overlapping requests", async (t) => {
  const dir = tempDir(t);
  const win = {};
  const wc = fakeWc();
  await assert.rejects(savePage(wc, win, dialogReturning({ canceled: false, filePath: path.join(dir, "a.pdf") }), "html", () => true), /网页或格式无效/);
  await assert.rejects(savePage(wc, win, dialogReturning({ canceled: false, filePath: path.join(dir, "a.pdf") }), "pdf", () => false), /网页或格式无效/);
  await assert.rejects(savePage(wc, win, dialogReturning({ canceled: false, filePath: path.join(dir, "a.txt") }), "pdf", () => true), /扩展名/);
  let checks = 0;
  await assert.rejects(
    savePage(wc, win, dialogReturning({ canceled: false, filePath: path.join(dir, "b.pdf") }), "pdf", () => ++checks === 1),
    /页面已切换或文件扩展名不正确/,
  );
  assert.deepEqual(leftoverTemps(dir), []);

  let release;
  const gate = new Promise((resolve) => { release = resolve; });
  const slowDialog = { showSaveDialog: () => gate };
  const first = savePage(wc, win, slowDialog, "pdf", () => true);
  await assert.rejects(savePage(wc, win, slowDialog, "pdf", () => true), /请先完成当前保存/);
  release({ canceled: true });
  assert.equal(await first, false);
  assert.equal(await savePage(wc, win, dialogReturning({ canceled: false, filePath: path.join(dir, "after.pdf") }), "pdf", () => true), true);
});

test("PDF saves reject wrong magic and translate unexpected write errors without leaving temp files", async (t) => {
  const dir = tempDir(t);
  const win = {};
  const target = path.join(dir, "bad.pdf");
  await assert.rejects(
    savePage(fakeWc({ pdf: Buffer.from("not a pdf") }), win, dialogReturning({ canceled: false, filePath: target }), "pdf", () => true),
    /网页已变化或文件超过 64 MiB/,
  );
  assert.equal(fs.existsSync(target), false);
  assert.deepEqual(leftoverTemps(dir), []);
  await assert.rejects(
    savePage(fakeWc({ pdfError: new Error("printer exploded") }), win, dialogReturning({ canceled: false, filePath: target }), "pdf", () => true),
    /无法保存网页/,
  );
  const directoryTarget = path.join(dir, "occupied.pdf");
  fs.mkdirSync(directoryTarget);
  await assert.rejects(
    savePage(fakeWc(), win, dialogReturning({ canceled: false, filePath: directoryTarget }), "pdf", () => true),
    /无法保存网页/,
  );
  assert.equal(fs.statSync(directoryTarget).isDirectory(), true);
  assert.deepEqual(leftoverTemps(dir), []);
});

test("PNG saves reject incomplete or detached captures and always detach the debugger", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "shot.png");
  const win = {};
  const short = fakeDebugger({ shot: { data: pngBuffer(400, 100).toString("base64") } });
  await assert.rejects(savePage(fakeWc({ debugger: short }), win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /网页截图不完整/);
  assert.equal(short.detachCalls, 1);
  assert.equal(short.attached, false);

  const badSignature = pngBuffer(400, 1200);
  badSignature[0] = 0;
  const broken = fakeDebugger({ shot: { data: badSignature.toString("base64") } });
  await assert.rejects(savePage(fakeWc({ debugger: broken }), win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /网页截图不完整/);
  assert.equal(broken.detachCalls, 1);

  const detaching = fakeDebugger({
    shot: (params, dbg) => {
      dbg.emit("detach");
      return { data: pngBuffer(400, 1200).toString("base64") };
    },
  });
  await assert.rejects(savePage(fakeWc({ debugger: detaching }), win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /网页已变化|截图过大/);
  assert.equal(detaching.detachCalls, 0);

  const tooLarge = fakeDebugger({ metrics: { cssContentSize: { width: 9000, height: 100 } } });
  await assert.rejects(savePage(fakeWc({ debugger: tooLarge }), win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /太长或过宽/);
  assert.equal(tooLarge.detachCalls, 1);
  assert.equal(fs.existsSync(target), false);
  assert.deepEqual(leftoverTemps(dir), []);

  const already = fakeDebugger();
  already.attached = true;
  const busyWc = fakeWc({ debugger: already });
  await assert.rejects(savePage(busyWc, win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /结束当前网页调试/);
  assert.equal(already.attachCalls, 0);
  assert.equal(already.detachCalls, 0);
  const devtoolsWc = fakeWc({ devtools: true });
  await assert.rejects(savePage(devtoolsWc, win, dialogReturning({ canceled: false, filePath: target }), "png", () => true), /结束当前网页调试/);
  assert.equal(devtoolsWc.debugger.attachCalls, 0);
});

test("PNG capture re-attaches the page view before attaching and releases it afterwards", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "attached.png");
  const events = [];
  const dbg = fakeDebugger();
  const attach = dbg.attach;
  const detach = dbg.detach;
  dbg.attach = () => { events.push("debugger:attach"); attach(); };
  dbg.detach = () => { events.push("debugger:detach"); detach(); };
  const ok = await savePage(fakeWc({ debugger: dbg }), {}, dialogReturning({ canceled: false, filePath: target }), "png", () => true, () => {
    events.push("view:attach");
    return () => events.push("view:release");
  });
  assert.equal(ok, true);
  assert.deepEqual(events, ["view:attach", "debugger:attach", "debugger:detach", "view:release"]);

  const failed = [];
  const broken = fakeDebugger({ shot: { data: pngBuffer(400, 100).toString("base64") } });
  await assert.rejects(
    savePage(fakeWc({ debugger: broken }), {}, dialogReturning({ canceled: false, filePath: target }), "png", () => true, () => {
      failed.push("attach");
      return () => failed.push("release");
    }),
    /网页截图不完整/,
  );
  assert.deepEqual(failed, ["attach", "release"]);

  const busy = fakeDebugger();
  busy.attached = true;
  let touched = 0;
  await assert.rejects(
    savePage(fakeWc({ debugger: busy }), {}, dialogReturning({ canceled: false, filePath: target }), "png", () => true, () => {
      touched += 1;
      return () => {};
    }),
    /结束当前网页调试/,
  );
  assert.equal(touched, 0);

  let pdfTouched = 0;
  await savePage(fakeWc(), {}, dialogReturning({ canceled: false, filePath: path.join(dir, "plain.pdf") }), "pdf", () => true, () => {
    pdfTouched += 1;
    return () => {};
  });
  assert.equal(pdfTouched, 0);

  const releaseThrows = path.join(dir, "release-throws.png");
  assert.equal(
    await savePage(fakeWc(), {}, dialogReturning({ canceled: false, filePath: releaseThrows }), "png", () => true, () => () => {
      throw new Error("release failed");
    }),
    true,
  );
  assert.ok(fs.existsSync(releaseThrows));
});

test("PNG capture times out after 20 seconds and still detaches the debugger", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "slow.png");
  const dbg = fakeDebugger({ metrics: () => new Promise(() => {}) });
  const wc = fakeWc({ debugger: dbg });
  const original = global.setTimeout;
  const delays = [];
  global.setTimeout = (callback, delay) => {
    delays.push(delay);
    callback();
    return { fake: true };
  };
  try {
    await assert.rejects(
      savePage(wc, {}, dialogReturning({ canceled: false, filePath: target }), "png", () => true),
      /截图超时/,
    );
  } finally {
    global.setTimeout = original;
  }
  assert.deepEqual(delays, [20000]);
  assert.equal(dbg.detachCalls, 1);
  assert.equal(dbg.attached, false);
  assert.equal(fs.existsSync(target), false);
  assert.deepEqual(leftoverTemps(dir), []);
});

test("viewport screenshot captures the visible surface without full-page metrics", async (t) => {
  const dir = tempDir(t);
  const target = path.join(dir, "viewport.png");
  const dbg = fakeDebugger({ shot: { data: pngBuffer(800, 600).toString("base64") } });
  const wc = fakeWc({ debugger: dbg });
  const calls = [];
  const ok = await savePage(
    wc, {}, dialogReturning({ canceled: false, filePath: target }, calls),
    "png", () => true, () => () => {}, { viewport: true },
  );
  assert.equal(ok, true);
  assert.equal(calls[0].options.title, "保存可见区域截图");
  assert.equal(dbg.commands.some((command) => command.method === "Page.getLayoutMetrics"), false);
  const shot = dbg.commands.find((command) => command.method === "Page.captureScreenshot");
  assert.equal(shot.params.captureBeyondViewport, false);
  assert.equal(Object.hasOwn(shot.params, "clip"), false);
  assert.equal(fs.readFileSync(target).readUInt32BE(20), 600);
  assert.equal(dbg.attachCalls, 1);
  assert.equal(dbg.detachCalls, 1);
});

test("viewport copy returns a PNG buffer and rejects non-PNG or stale pages", async (t) => {
  const dbg = fakeDebugger({ shot: { data: pngBuffer(640, 480).toString("base64") } });
  const wc = fakeWc({ debugger: dbg });
  const data = await copyScreenshot(wc, () => true, () => () => {});
  assert.equal(data.readUInt32BE(16), 640);
  assert.equal(data.readUInt32BE(20), 480);
  assert.equal(dbg.detachCalls, 1);
  await assert.rejects(() => copyScreenshot(wc, () => false, () => () => {}), /网页或格式无效/);
  const dir = tempDir(t);
  await assert.rejects(
    () => savePage(wc, {}, dialogReturning({ canceled: false, filePath: path.join(dir, "x.pdf") }),
      "pdf", () => true, () => () => {}, { viewport: true }),
    /网页或格式无效/,
  );
});
