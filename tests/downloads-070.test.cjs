const test = require("node:test");
const assert = require("node:assert/strict");
const os = require("node:os");
const path = require("node:path");
const fs = require("node:fs");
const http = require("node:http");
const { RateGate, limits, selected } = require("../desktop/rate.cjs");
const { DownloadManager } = require("../desktop/downloads.cjs");

test("rate gate validates limits and chunk sizes and resolves immediately when unlimited", async () => {
  const gate = new RateGate();
  for (const invalid of [-1, 1, 64, 16385, "128", null, NaN, 128.5])
    assert.throws(() => gate.set(invalid), /无效的下载限速/, String(invalid));
  for (const valid of limits) gate.set(valid);
  gate.set(0);
  await gate.take(16384, new AbortController().signal);
  gate.set(128);
  for (const size of [-1, 16385, 1.5, "16"])
    assert.throws(() => gate.take(size, new AbortController().signal), /无效的下载块/, String(size));
});

test("rate gate paces chunks according to the configured KiB/s", async () => {
  const gate = new RateGate();
  gate.set(128); // 128 KiB/s: each 16 KiB chunk waits about 125 ms.
  const signal = new AbortController().signal;
  const started = performance.now();
  await gate.take(16384, signal);
  await gate.take(16384, signal);
  const elapsed = performance.now() - started;
  assert.ok(elapsed >= 180, `expected throttling, took ${elapsed}ms`);
  assert.ok(elapsed < 5000, `unexpected stall, took ${elapsed}ms`);
});

test("aborted rate-gate waiters reject with the abort reason and never block later chunks", async () => {
  const gate = new RateGate();
  gate.set(128);
  const controller = new AbortController();
  const waiting = gate.take(16384, controller.signal);
  controller.abort(new Error("用户暂停"));
  await assert.rejects(waiting, /用户暂停/);
  await assert.rejects(gate.take(1, controller.signal), /用户暂停/);
  gate.set(0);
  await gate.take(16384, new AbortController().signal);
});

test("batch selection accepts only bounded unique ids and matching statuses", () => {
  const items = [
    { id: "a", status: "queued" },
    { id: "b", status: "downloading" },
    { id: "c", status: "paused" },
    { id: "d", status: "failed" },
    { id: "e", status: "completed" },
  ];
  assert.deepEqual(selected(items, ["a", "b"], "pause").map((i) => i.id), ["a", "b"]);
  assert.deepEqual(selected(items, ["c", "d"], "resume").map((i) => i.id), ["c"]);
  assert.deepEqual(selected(items, ["d", "e"], "retry").map((i) => i.id), ["d"]);
  assert.deepEqual(selected(items, ["e"], "removeCompleted").map((i) => i.id), ["e"]);
  for (const bad of [
    ["a", "a"],
    [],
    null,
    "a",
    Array.from({ length: 101 }, (_, i) => String(i)),
    [""],
    ["x".repeat(65)],
    [1],
    undefined,
  ])
    assert.throws(() => selected(items, bad, "pause"), /请选择 1 至 100 个/, String(bad));
  for (const command of ["cancel", "", undefined, "remove", "pauseAll"])
    assert.throws(() => selected(items, ["a"], command), /请选择 1 至 100 个/, String(command));
});

test("download batch updates eligible tasks, persists sanitized state and keeps completed files", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-batch-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const statePath = path.join(dir, "downloads.json");
  const manager = new DownloadManager({
    directory: path.join(dir, "files"),
    statePath,
    fetcher() {
      throw new Error("unexpected network request");
    },
    emit() {},
  });
  let pumped = 0;
  manager.pump = () => { pumped++; };
  const completedFile = path.join(dir, "completed.bin");
  fs.writeFileSync(completedFile, "kept");
  manager.items = [
    { id: "queued", status: "queued", speed: 120, samples: [1, 2, 3], headers: { Cookie: "secret" }, name: "a", url: "https://dl.example/a", path: path.join(dir, "a.part"), total: 1, received: 0, connections: 1, chunks: [] },
    { id: "failed", status: "failed", error: "网络错误", speed: 0, samples: [], name: "b", url: "https://dl.example/b", path: path.join(dir, "b.part"), total: 1, received: 0, connections: 1, chunks: [] },
    { id: "done", status: "completed", speed: 0, samples: [], name: "c", url: "https://dl.example/c", path: completedFile, total: 1, received: 1, connections: 1, chunks: [] },
  ];
  const paused = await manager.batch(["queued", "done", "missing"], "pause");
  assert.deepEqual(paused, { changed: 1, skipped: 2 });
  assert.equal(manager.items[0].status, "paused");
  assert.equal(manager.items[0].speed, 0);
  const resumed = await manager.batch(["queued"], "resume");
  assert.deepEqual(resumed, { changed: 1, skipped: 0 });
  assert.equal(manager.items[0].status, "queued");
  assert.equal(pumped, 1);
  const retried = await manager.batch(["failed"], "retry");
  assert.deepEqual(retried, { changed: 1, skipped: 0 });
  assert.equal(manager.items[1].status, "queued");
  assert.equal(manager.items[1].error, undefined);
  assert.equal(pumped, 2);
  const again = await manager.batch(["failed"], "retry");
  assert.deepEqual(again, { changed: 0, skipped: 1 });
  assert.equal(pumped, 3); // The queue is pumped once more, but nothing is eligible to start.
  const removed = await manager.batch(["done"], "removeCompleted");
  assert.deepEqual(removed, { changed: 1, skipped: 0 });
  assert.deepEqual(manager.items.map((i) => i.id), ["queued", "failed"]);
  assert.equal(fs.readFileSync(completedFile, "utf8"), "kept");
  const savedText = fs.readFileSync(statePath, "utf8");
  const saved = JSON.parse(savedText);
  assert.ok(saved.every((item) => !("samples" in item) && !("headers" in item)));
  assert.ok(!savedText.includes("secret"));
  await assert.rejects(manager.batch(["queued"], "bogus"), /请选择 1 至 100 个/);
  manager.shuttingDown = true;
  await assert.rejects(manager.batch(["failed"], "retry"), /正在退出/);
});

test("single download retry only re-queues failed tasks and snapshot keeps the last 40 samples", async (t) => {
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-action-"));
  t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const manager = new DownloadManager({
    directory: path.join(dir, "files"),
    statePath: path.join(dir, "downloads.json"),
    fetcher() {
      throw new Error("unexpected network request");
    },
    emit() {},
  });
  let pumped = 0;
  manager.pump = () => { pumped++; };
  manager.items = [
    { id: "failed", status: "failed", error: "网络错误", speed: 0, name: "a", url: "https://dl.example/a", path: path.join(dir, "a"), total: 1, received: 0, connections: 1, chunks: [] },
    { id: "paused", status: "paused", speed: 0, name: "b", url: "https://dl.example/b", path: path.join(dir, "b"), total: 1, received: 0, connections: 1, chunks: [] },
    { id: "done", status: "completed", speed: 0, name: "c", url: "https://dl.example/c", path: path.join(dir, "c"), total: 1, received: 1, connections: 1, chunks: [] },
  ];
  await manager.action("failed", "retry");
  assert.equal(manager.items[0].status, "queued");
  assert.equal(manager.items[0].error, undefined);
  assert.equal(pumped, 1);
  await manager.action("paused", "retry");
  assert.equal(manager.items[1].status, "paused");
  assert.equal(pumped, 1);
  await manager.action("paused", "resume");
  assert.equal(manager.items[1].status, "queued");
  assert.equal(pumped, 2);
  manager.items[0].samples = Array.from({ length: 45 }, (_, i) => i);
  manager.items[0].headers = { Cookie: "secret" };
  const snap = manager.snapshot()[0];
  assert.equal(snap.samples.length, 40);
  assert.equal(snap.samples[0], 5);
  assert.equal(snap.samples[39], 44);
  assert.ok(!("headers" in snap) && !("chunks" in snap));
  manager.persist(true);
  assert.ok(!fs.readFileSync(path.join(dir, "downloads.json"), "utf8").includes("samples"));
});

test("download manager applies its configured rate limit to real transfers", async (t) => {
  const data = Buffer.alloc(64 * 1024, 7);
  const server = http.createServer((req, res) => {
    res.writeHead(200, { "Content-Length": data.length });
    res.end(data);
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-rate-download-"));
  const manager = new DownloadManager({
    directory: path.join(dir, "files"),
    statePath: path.join(dir, "downloads.json"),
    fetcher: (url, options) => fetch(url, options),
    emit() {},
    connections: () => 4,
  });
  t.after(async () => {
    await manager.shutdown();
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  manager.setRateLimit(128); // 128 KiB/s: 64 KiB takes about half a second.
  const started = performance.now();
  const id = await manager.add(`http://127.0.0.1:${server.address().port}/limited`);
  for (let i = 0; i < 200; i++) {
    const item = manager.items.find((x) => x.id === id);
    if (["completed", "failed"].includes(item?.status)) break;
    await new Promise((resolve) => setTimeout(resolve, 25));
  }
  const elapsed = performance.now() - started;
  const item = manager.items.find((x) => x.id === id);
  assert.equal(item.status, "completed", item.error);
  assert.ok(elapsed >= 350, `expected rate limiting, took ${elapsed}ms`);
  assert.ok(elapsed < 8000, `unexpected stall, took ${elapsed}ms`);
  assert.deepEqual(fs.readFileSync(item.path), data);
});

async function waitForDownload(manager, id, statuses, timeout = 6000) {
  const deadline = Date.now() + timeout;
  while (Date.now() < deadline) {
    const item = manager.items.find((x) => x.id === id);
    if (item && statuses.includes(item.status)) return item;
    await new Promise((resolve) => setTimeout(resolve, 20));
  }
  const item = manager.items.find((x) => x.id === id);
  assert.fail(`download did not reach ${statuses.join("/")}: ${item?.status} ${item?.error || ""}`);
}

async function withDownloadServer(t, handler, managerOptions = {}) {
  const server = http.createServer(handler);
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-stream-download-"));
  const manager = new DownloadManager({
    directory: path.join(dir, "files"),
    statePath: path.join(dir, "downloads.json"),
    fetcher: (url, options) => fetch(url, options),
    emit() {},
    ...managerOptions,
  });
  t.after(async () => {
    await manager.shutdown();
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  return { server, manager, url: (pathname = "/file") => `http://127.0.0.1:${server.address().port}${pathname}` };
}

test("download manager keeps streaming bodies alive beyond the header timeout", async (t) => {
  const data = Buffer.alloc(64 * 1024, 9);
  // Ignore Range so the probe response itself is streamed as the full body.
  const { manager, url } = await withDownloadServer(t, (req, res) => {
    res.writeHead(200, { "Content-Length": data.length });
    let offset = 0;
    const timer = setInterval(() => {
      const end = Math.min(data.length, offset + 4096);
      res.write(data.subarray(offset, end));
      offset = end;
      if (offset === data.length) { clearInterval(timer); res.end(); }
    }, 25);
    res.on("close", () => clearInterval(timer));
  }, { timeout: 120 });
  const id = await manager.add(url());
  const item = await waitForDownload(manager, id, ["completed", "failed"]);
  assert.equal(item.status, "completed", item.error);
  assert.deepEqual(fs.readFileSync(item.path), data);
});

test("ranged downloads survive slow chunks without exhausting retries", async (t) => {
  const data = Buffer.alloc(1024 * 1024, 5);
  const etag = '"mica-slow-range"';
  const { manager, url } = await withDownloadServer(t, (req, res) => {
    const match = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range || "");
    if (!match) {
      res.writeHead(200, { "Content-Length": data.length, ETag: etag });
      res.end(data);
      return;
    }
    const start = Number(match[1]);
    const end = Math.min(Number(match[2]), data.length - 1);
    res.writeHead(206, {
      "Content-Length": end - start + 1,
      "Content-Range": `bytes ${start}-${end}/${data.length}`,
      ETag: etag,
    });
    let offset = start;
    const timer = setInterval(() => {
      const next = Math.min(end + 1, offset + 4096);
      res.write(data.subarray(offset, next));
      offset = next;
      if (offset === end + 1) { clearInterval(timer); res.end(); }
    }, 10);
    res.on("close", () => clearInterval(timer));
  }, { timeout: 100, connections: () => 4 });
  const id = await manager.add(url());
  const item = await waitForDownload(manager, id, ["completed", "failed"]);
  assert.equal(item.status, "completed", item.error);
  assert.deepEqual(fs.readFileSync(item.path), data);
  assert.equal(item.connections, 2);
});

test("download manager still times out when response headers never arrive", async (t) => {
  const { manager, url } = await withDownloadServer(t, () => {}, { timeout: 120 });
  const id = await manager.add(url());
  const item = await waitForDownload(manager, id, ["failed", "completed"]);
  assert.equal(item.status, "failed");
  assert.match(item.error, /连接超时/);
});

test("download manager times out a body that stalls mid-transfer", async (t) => {
  const { manager, url } = await withDownloadServer(t, (req, res) => {
    res.writeHead(200, { "Content-Length": 1024 });
    res.write(Buffer.alloc(16, 1));
  }, { timeout: 150 });
  const id = await manager.add(url());
  const item = await waitForDownload(manager, id, ["failed", "completed"]);
  assert.equal(item.status, "failed");
  assert.match(item.error, /下载超时/);
});

test("206 probes without a usable Content-Range fall back to the full 200 body", async (t) => {
  const data = Buffer.alloc(96 * 1024, 3);
  let probes = 0, full = 0;
  const { manager, url } = await withDownloadServer(t, (req, res) => {
    if (req.headers.range) {
      probes++;
      // A 206 whose Content-Range cannot name the total size must not supply the
      // file length: its Content-Length only describes the single requested byte.
      res.writeHead(206, { "Content-Length": 1, "Content-Range": "bytes 0-0/*" });
      res.end(data.subarray(0, 1));
      return;
    }
    full++;
    res.writeHead(200, { "Content-Length": data.length });
    res.end(data);
  });
  const id = await manager.add(url());
  const item = await waitForDownload(manager, id, ["completed", "failed"]);
  assert.equal(item.status, "completed", item.error);
  assert.deepEqual(fs.readFileSync(item.path), data);
  assert.equal(item.total, data.length);
  assert.ok(probes >= 1 && full === 1);
});

test("resumed ranged downloads report the chunks they actually run", async (t) => {
  const data = Buffer.alloc(2 * 1024 * 1024, 6);
  const etag = '"mica-resume-chunks"';
  let desired = 16;
  const { manager, url } = await withDownloadServer(t, (req, res) => {
    const match = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range || "");
    if (!match) {
      res.writeHead(200, { "Content-Length": data.length, ETag: etag });
      res.end(data);
      return;
    }
    const start = Number(match[1]);
    const end = Math.min(Number(match[2]), data.length - 1);
    res.writeHead(206, {
      "Content-Length": end - start + 1,
      "Content-Range": `bytes ${start}-${end}/${data.length}`,
      ETag: etag,
    });
    let offset = start;
    const timer = setInterval(() => {
      const next = Math.min(end + 1, offset + 8192);
      res.write(data.subarray(offset, next));
      offset = next;
      if (offset === end + 1) { clearInterval(timer); res.end(); }
    }, 30);
    res.on("close", () => clearInterval(timer));
  }, { connections: () => desired, timeout: 5000 });
  const id = await manager.add(url());
  const started = await waitForDownload(manager, id, ["downloading"]);
  for (let i = 0; i < 200 && !(started.connections === 4 && started.received > 0); i++)
    await new Promise((resolve) => setTimeout(resolve, 10));
  assert.equal(started.connections, 4); // 2 MiB split into 512 KiB chunks.
  assert.ok(started.received > 0);
  await manager.action(id, "pause");
  desired = 2;
  await manager.action(id, "resume");
  const item = await waitForDownload(manager, id, ["completed", "failed"], 15000);
  assert.equal(item.status, "completed", item.error);
  assert.deepEqual(fs.readFileSync(item.path), data);
  assert.equal(item.connections, 4);
});
