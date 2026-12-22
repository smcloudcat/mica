const test = require("node:test");
const assert = require("node:assert/strict");
const os = require("node:os");
const path = require("node:path");
const fs = require("node:fs");
const http = require("node:http");
const {
  normalizeUrl,
  httpUrl,
  safeFilename,
  parseProfile,
  runtimeConfig,
  compareVersions,
} = require("../shared/core.cjs");
const { DownloadManager } = require("../desktop/downloads.cjs");
test("navigation normalizes hosts and searches without enabling arbitrary schemes", () => {
  assert.equal(normalizeUrl("example.com"), "https://example.com/");
  assert.match(
    normalizeUrl("search two words"),
    /search\?q=search%20two%20words/,
  );
  assert.equal(normalizeUrl("localhost:8080"), "https://localhost:8080/");
  assert.throws(() => normalizeUrl("file:///etc/passwd"));
  assert.throws(() => normalizeUrl("javascript:alert(1)"));
  assert.throws(() => normalizeUrl("https://user:pass@example.com"));
});
test("subscription parser rejects unsafe YAML and only accepts supported proxy nodes", () => {
  const p = parseProfile(
    'proxies:\n  - name: "clean"\n    type: ss\n    server: node.example\n    port: 443\n    cipher: aes-128-gcm\n    password: secret\n    skip-cert-verify: false\n  - name: other\n    type: socks5\n    server: proxy.example.net\n    port: 7890\n',
  );
  assert.equal(p.length, 2);
  assert.equal(p[0]["skip-cert-verify"], false);
  assert.throws(() => parseProfile("proxies:\n  - &anchor\n    name: bad\n"));
  assert.throws(() =>
    parseProfile(
      "proxies:\n  - name: bad\n    type: direct\n    server: localhost\n    port: 1080\n",
    ),
  );
  assert.throws(() =>
    parseProfile(
      "proxies:\n  - name: node\n    type: ss\n    server: host\n    port: 443\n    skip-cert-verify: true\n",
    ),
  );
});
test("subscription and node destinations exclude private, mapped and reserved addresses", () => {
  const { publicAddress, publicHostname } = require("../shared/core.cjs");
  for (const ip of [
    "127.0.0.1",
    "10.0.0.1",
    "172.16.0.1",
    "192.168.1.1",
    "169.254.169.254",
    "100.64.0.1",
    "0.0.0.0",
    "::1",
    "::ffff:127.0.0.1",
    "fc00::1",
    "fe80::1",
    "2001:db8::1",
  ])
    assert.equal(publicAddress(ip), false, ip);
  assert.equal(publicAddress("1.1.1.1"), true);
  assert.equal(publicAddress("2606:4700:4700::1111"), true);
  assert.equal(publicHostname("node.example.com"), true);
  assert.equal(publicHostname("localhost"), false);
  assert.equal(publicHostname("node.local"), false);
  assert.throws(() =>
    parseProfile(
      "proxies:\n  - name: unsafe\n    type: socks5\n    server: 127.0.0.1\n    port: 7890\n",
    ),
  );
});
test("profile output ignores imported rules and disables TUN and DNS", () => {
  const cfg = runtimeConfig(
    parseProfile(
      "proxies:\n  - name: safe\n    type: socks5\n    server: example.test\n    port: 443\n",
    ),
    17890,
    24400,
    "test-secret",
  );
  assert.equal(cfg["allow-lan"], false);
  assert.equal(cfg["bind-address"], "127.0.0.1");
  assert.equal(cfg.tun.enable, false);
  assert.equal(cfg.dns.enable, false);
  assert.deepEqual(cfg.rules, ["MATCH,Mica"]);
  assert.equal(cfg["proxy-groups"][0].proxies[0], "safe");
});
test("download filenames never escape download directories", () => {
  assert.match(safeFilename("../../CON"), /^download-/);
  assert.equal(safeFilename("A:bad?.zip"), "bad_.zip");
  assert.throws(() => httpUrl("javascript:alert(1)"));
  assert.equal(httpUrl("https://example.org"), "https://example.org/");
});
test("update versions compare prereleases and release versions", () => {
  assert.equal(compareVersions("v1.0.0", "1.0.1"), -1);
  assert.equal(compareVersions("1.2.0", "1.2.0-beta.3"), 1);
  assert.equal(compareVersions("1.0.0-beta.2", "1.0.0-beta.10"), -1);
  assert.throws(() => compareVersions("latest", "1.0.0"));
});
test("range downloader assembles independent slices with exact content", async (t) => {
  const data = Buffer.from(
    Array.from({ length: 2097152 }, (_, i) => (i * 13 + 87) % 256),
  );
  let probes = 0;
  let ranges = [];
  const server = http.createServer((req, res) => {
    if (req.url != "/asset") {
      res.writeHead(404).end();
      return;
    }
    const range = req.headers.range;
    if (!range) {
      res.writeHead(200, {
        "Content-Length": data.length,
        "Accept-Ranges": "bytes",
        ETag: '"stable"',
      });
      res.end(data);
      return;
    }
    if (range === "bytes=0-0") {
      probes++;
      res.writeHead(206, {
        "Content-Length": 1,
        "Content-Range": `bytes 0-0/${data.length}`,
        "Accept-Ranges": "bytes",
        ETag: '"stable"',
      });
      res.end(data.subarray(0, 1));
      return;
    }
    const match = /bytes=(\d+)-(\d+)/.exec(range);
    assert.ok(match);
    const start = Number(match[1]),
      end = Number(match[2]);
    ranges.push([start, end]);
    res.writeHead(206, {
      "Content-Length": end - start + 1,
      "Content-Range": `bytes ${start}-${end}/${data.length}`,
      "Accept-Ranges": "bytes",
      ETag: '"stable"',
    });
    res.end(data.subarray(start, end + 1));
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-range-test-"));
  const base = `http://127.0.0.1:${server.address().port}/asset`;
  t.after(async () => {
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  const snapshots = [];
  const manager = new DownloadManager({
    directory: path.join(dir, "downloads"),
    statePath: path.join(dir, "state.json"),
    fetcher: (url, options) => fetch(url, options),
    emit: () => {},
    connections: () => 4,
  });
  const id = await manager.add(base);
  for (let i = 0; i < 120; i++) {
    const item = manager.items.find((x) => x.id === id);
    if (item?.status === "completed" || item?.status === "failed") break;
    await new Promise((resolve) => setTimeout(resolve, 100));
  }
  const item = manager.items.find((x) => x.id === id);
  assert.equal(item.status, "completed", item.error);
  assert.equal(probes, 1);
  assert.equal(ranges.length, 4);
  assert.equal(fs.readFileSync(item.path).compare(data), 0);
  assert.equal(manager.snapshot()[0].status, "completed");
});

test("paused Range download resumes existing slices after manager restart", async (t) => {
  const data = Buffer.alloc(2 * 1024 * 1024);
  for (let i = 0; i < data.length; i++) data[i] = (i * 7) % 251;
  let resumed = false;
  let reusedOffset = false;
  const server = http.createServer((req, res) => {
    const m = /^bytes=(\d+)-(\d+)$/.exec(req.headers.range || "");
    const start = m ? Number(m[1]) : 0,
      end = m ? Number(m[2]) : data.length - 1;
    if (resumed && start > 0 && start % (512 * 1024) !== 0) reusedOffset = true;
    res.writeHead(m ? 206 : 200, {
      "Content-Length": end - start + 1,
      ...(m ? { "Content-Range": `bytes ${start}-${end}/${data.length}` } : {}),
      ETag: '"unchanged"',
    });
    let offset = start;
    const timer = setInterval(() => {
      if (offset > end) {
        clearInterval(timer);
        res.end();
        return;
      }
      const stop = Math.min(end + 1, offset + 16384);
      res.write(data.subarray(offset, stop));
      offset = stop;
    }, 8);
    res.on("close", () => clearInterval(timer));
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-resume-"));
  let manager;
  t.after(async () => {
    await manager?.shutdown();
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  const options = {
    directory: path.join(dir, "files"),
    statePath: path.join(dir, "tasks.json"),
    fetcher: (url, opts) => fetch(url, opts),
    emit: () => {},
    connections: () => 4,
  };
  manager = new DownloadManager(options);
  const id = await manager.add(
    `http://127.0.0.1:${server.address().port}/file`,
  );
  const wait = async (fn) => {
    const end = Date.now() + 15000;
    while (!fn()) {
      if (Date.now() > end) throw Error("download condition timed out");
      await new Promise((resolve) => setTimeout(resolve, 15));
    }
  };
  await wait(() => manager.items[0].received > 65536);
  await manager.action(id, "pause");
  const bytes = manager.items[0].received;
  assert.ok(bytes > 0 && bytes < data.length);
  assert.equal(manager.items[0].status, "paused");
  manager = new DownloadManager(options);
  assert.equal(manager.items[0].received, bytes);
  resumed = true;
  await manager.action(id, "resume");
  await wait(() => ["completed", "failed"].includes(manager.items[0].status));
  assert.equal(manager.items[0].status, "completed", manager.items[0].error);
  assert.equal(reusedOffset, true);
  assert.deepEqual(fs.readFileSync(manager.items[0].path), data);
});

test("download falls back to a single connection for servers without Range", async (t) => {
  const data = Buffer.from("real single-connection content");
  const server = http.createServer((req, res) => {
    res.writeHead(200, { "Content-Length": data.length });
    res.end(data);
  });
  await new Promise((resolve) => server.listen(0, "127.0.0.1", resolve));
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), "mica-single-"));
  const manager = new DownloadManager({
    directory: dir,
    statePath: path.join(dir, "tasks.json"),
    fetcher: (u, o) => fetch(u, o),
    emit: () => {},
    connections: () => 16,
  });
  t.after(async () => {
    await manager.shutdown();
    server.closeAllConnections();
    await new Promise((resolve) => server.close(resolve));
    fs.rmSync(dir, { recursive: true, force: true });
  });
  await manager.add(`http://127.0.0.1:${server.address().port}/bad%name`);
  for (let i = 0; i < 100 && manager.items[0].status !== "completed"; i++)
    await new Promise((resolve) => setTimeout(resolve, 20));
  const item = manager.items[0];
  assert.equal(item.status, "completed", item.error);
  assert.equal(item.connections, 1);
  assert.deepEqual(fs.readFileSync(item.path), data);
});
