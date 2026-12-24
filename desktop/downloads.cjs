const fs = require("node:fs");
const path = require("node:path");
const crypto = require("node:crypto");
const { safeFilename, httpUrl } = require("../shared/core.cjs");
const {RateGate,selected} = require('./rate.cjs');
const requestStates = new WeakMap();
class DownloadManager {
  gate = new RateGate();
  setRateLimit(kib) { this.gate.set(kib); }
  async batch(ids,command) {
    if (this.shuttingDown) throw new Error('浏览器正在退出');
    const rows=selected(this.items,ids,command);
    if (command==='removeCompleted') this.items=this.items.filter(row=>!rows.includes(row));
    else if (command==='pause') {
      const jobs=[];
      for (const item of rows) {
        item.status='paused';item.speed=0;
        const job=this.running.get(item.id);
        if (job) {job.controller.abort(new Error('用户暂停'));jobs.push(job.finished);}
      }
      await Promise.allSettled(jobs);
    } else {
      for (const row of rows) {row.status='queued';delete row.error;}
      this.pump();
    }
    this.persist(true);
    return {changed:rows.length,skipped:ids.length-rows.length};
  }
  constructor({ directory, statePath, fetcher, emit, connections = () => 8, timeout = 60000 }) {
    this.directory = directory;
    this.statePath = statePath;
    this.fetcher = fetcher;
    this.emit = emit;
    this.connections = connections;
    this.timeout = Number.isFinite(timeout) && timeout > 0 ? timeout : 60000;
    this.items = [];
    this.running = new Map();
    this.shuttingDown = false;
    this.shutdownPromise = null;
    fs.mkdirSync(directory, { recursive: true });
    try {
      this.items = JSON.parse(fs.readFileSync(statePath, "utf8")).map(
        (item) => ({
          ...item,
          speed: 0,
          samples: [],
          status: ["downloading", "queued"].includes(item.status)
            ? "paused"
            : item.status,
        }),
      );
    } catch {}
    this.lastEmit = 0;
  }
  snapshot() {
    return this.items.map(
      ({ chunks, etag, lastModified, headers, ...item }) => ({
        ...item,
        samples: Array.isArray(item.samples) ? item.samples.slice(-40) : [],
      }),
    );
  }
  persist(force = false) {
    if (!force && Date.now() - this.lastEmit < 220) return;
    this.lastEmit = Date.now();
    const temp = `${this.statePath}.${process.pid}.tmp`;
    fs.writeFileSync(
      temp,
      JSON.stringify(
        this.items.map(({ headers, samples, ...item }) => item),
      ),
    );
    fs.renameSync(temp, this.statePath);
    this.emit();
  }
  async add(url, options = {}) {
    if (this.shuttingDown) throw new Error("浏览器正在退出，不能添加下载");
    url = httpUrl(url);
    if (this.items.length >= 100)
      throw new Error("请先清理部分下载任务（最多 100 个）");
    const id = crypto.randomUUID();
    let decoded;
    try {
      decoded = decodeURIComponent(
        new URL(url).pathname.split("/").pop() || "download",
      );
    } catch {
      decoded = "download";
    }
    const name = safeFilename(options.name || decoded);
    const item = {
      id,
      name,
      url,
      path: path.join(this.directory, `${id.slice(0, 8)}-${name}`),
      total: 0,
      received: 0,
      speed: 0,
      samples: [],
      connections: 1,
      status: "queued",
      chunks: [],
      headers: options.headers || {},
    };
    this.items.unshift(item);
    this.persist(true);
    this.pump();
    return id;
  }
  pump() {
    if (this.shuttingDown) return;
    for (const item of this.items)
      if (
        this.running.size < 3 &&
        item.status === "queued" &&
        !this.running.has(item.id)
      ) {
        const job = {
          controller: new AbortController(),
          handle: null,
          finished: null,
        };
        this.running.set(item.id, job);
        job.finished = this.run(item, job)
          .catch((error) => {
            if (item.status === "downloading") {
              item.status = "failed";
              item.error = error.message || "下载失败";
            }
          })
          .finally(() => {
            this.running.delete(item.id);
            item.speed = 0;
            this.persist(true);
            this.pump();
          });
      }
  }
  async request(url, options, signal) {
    const controller = new AbortController();
    const forward = () => controller.abort(signal.reason);
    if (signal.aborted) forward();
    else signal.addEventListener("abort", forward, { once: true });
    // This timer only guards connecting and receiving response headers. Bodies
    // are streamed under an idle timeout so long or rate-limited downloads are
    // never cut off just because they take more than a minute.
    const timer = setTimeout(
      () => controller.abort(new Error("连接超时，请重试")),
      this.timeout,
    );
    try {
      const response = await this.fetcher(url, {
        ...options,
        signal: controller.signal,
        redirect: "follow",
      });
      requestStates.set(response, { controller, forward, signal });
      return response;
    } catch (error) {
      signal.removeEventListener("abort", forward);
      if (signal.aborted) throw signal.reason;
      if (controller.signal.aborted) throw new Error("连接超时，请重试");
      throw error;
    } finally {
      clearTimeout(timer);
    }
  }
  release(response) {
    const state = requestStates.get(response);
    if (!state) return;
    requestStates.delete(response);
    state.signal.removeEventListener("abort", state.forward);
  }
  async discard(response) {
    this.release(response);
    try { await response?.body?.cancel(); } catch {}
  }
  async run(item, job) {
    item.status = "downloading";
    delete item.error;
    item.speed = 0;
    item.samples = [];
    this.persist(true);
    const signal = job.controller.signal;
    let probe = await this.request(
      item.url,
      {
        headers: {
          ...item.headers,
          Range: "bytes=0-0",
          "Accept-Encoding": "identity",
        },
      },
      signal,
    );
    if (![200, 206].includes(probe.status)) {
      await this.discard(probe);
      throw new Error(`服务器返回 HTTP ${probe.status}`);
    }
    const match = /^bytes 0-0\/(\d+)$/.exec(
      probe.headers.get("content-range") || "",
    );
    const etag = probe.headers.get("etag");
    const modified = probe.headers.get("last-modified");
    const validator = etag && !etag.startsWith("W/") ? etag : modified;
    const ranged =
      probe.status === 206 &&
      !!match &&
      (!probe.headers.get("content-encoding") ||
        probe.headers.get("content-encoding") === "identity");
    let total = ranged
      ? Number(match[1])
      : Number(probe.headers.get("content-length") || 0) || 0;
    if (ranged && (!Number.isSafeInteger(total) || total < 1)) {
      await this.discard(probe);
      throw new Error("服务器返回无效的文件长度");
    }
    const resume =
      ranged &&
      !!validator &&
      item.etag === validator &&
      item.total === total &&
      item.chunks.length > 0 &&
      fs.existsSync(`${item.path}.part`) &&
      item.chunks.every(
        (chunk) =>
          Number.isSafeInteger(chunk.done) &&
          chunk.done >= 0 &&
          chunk.done <= chunk.end - chunk.start + 1,
      );
    item.total = total;
    item.etag = validator || null;
    const n = ranged
      ? Math.min(
          this.connections(),
          Math.max(1, Math.floor(total / (512 * 1024))),
        )
      : 1;
    if (resume) item.connections = item.chunks.length;
    else {
      item.connections = n;
      item.received = 0;
      item.chunks = [];
      if (ranged)
        for (let i = 0; i < n; i++)
          item.chunks.push({
            start: Math.floor((i * total) / n),
            end: Math.floor(((i + 1) * total) / n) - 1,
            done: 0,
          });
    }
    const part = `${item.path}.part`;
    const handle = await fs.promises.open(part, resume ? "r+" : "w+");
    job.handle = handle;
    let sampleBytes = item.received,
      sampleTime = Date.now();
    const progress = () => {
      item.received = ranged
        ? item.chunks.reduce((n, c) => n + c.done, 0)
        : item.received;
      const now = Date.now();
      if (now - sampleTime > 500) {
        item.speed = Math.round(
          ((item.received - sampleBytes) * 1000) / (now - sampleTime),
        );
        item.samples = [...(item.samples || []), item.speed].slice(-40);
        sampleBytes = item.received;
        sampleTime = now;
      }
      this.persist();
    };
    const stream = async (response, chunk) => {
      if (!response.body) {
        this.release(response);
        throw new Error("服务器没有返回文件内容");
      }
      const state = requestStates.get(response);
      const reader = response.body.getReader();
      let idle;
      try {
        while (true) {
          if (signal.aborted) throw signal.reason;
          if (state) {
            clearTimeout(idle);
            idle = setTimeout(
              () => state.controller.abort(new Error("下载超时，请重试")),
              this.timeout,
            );
          }
          let result;
          try {
            result = await reader.read();
          } catch (error) {
            if (signal.aborted) throw signal.reason;
            throw error;
          } finally {
            clearTimeout(idle);
          }
          if (result.done) break;
          const value = result.value;
          const pos = chunk ? chunk.start + chunk.done : item.received;
          if (chunk && value.byteLength > chunk.end - pos + 1)
            throw new Error("分段响应超出预期边界");
          let offset = 0;
          while (offset < value.byteLength) {
            const size = Math.min(16384, value.byteLength - offset);
            await this.gate.take(size, signal);
            if (signal.aborted) throw signal.reason;
            const written = await handle.write(value, offset, size, pos + offset);
            if (!written.bytesWritten) throw new Error("磁盘写入失败");
            offset += written.bytesWritten;
            if (chunk) chunk.done += written.bytesWritten;
            else item.received += written.bytesWritten;
            progress();
          }
        }
      } finally {
        clearTimeout(idle);
        await reader.cancel().catch(() => {});
        this.release(response);
      }
      if (chunk && chunk.done !== chunk.end - chunk.start + 1)
        throw new Error("分段提前结束，请继续下载");
    };
    try {
      if (ranged) {
        await this.discard(probe);
        const tasks = item.chunks.map(async (chunk) => {
          if (chunk.done === chunk.end - chunk.start + 1) return;
          let lastError;
          for (let attempt = 0; attempt < 3; attempt++) {
            if (signal.aborted) throw signal.reason;
            try {
              const start = chunk.start + chunk.done;
              const headers = {
                ...item.headers,
                Range: `bytes=${start}-${chunk.end}`,
                "Accept-Encoding": "identity",
              };
              if (validator) headers["If-Range"] = validator;
              const response = await this.request(
                item.url,
                { headers },
                signal,
              );
              const expected = `bytes ${start}-${chunk.end}/${total}`;
              if (
                response.status !== 206 ||
                response.headers.get("content-range") !== expected
              ) {
                await this.discard(response);
                throw new Error("服务器分段信息已变化，请删除任务后重新下载");
              }
              await stream(response, chunk);
              return;
            } catch (error) {
              lastError = error;
              if (signal.aborted) throw error;
            }
          }
          throw lastError;
        });
        const results = await Promise.allSettled(tasks);
        const failed = results.find((r) => r.status === "rejected");
        if (failed) throw failed.reason;
      } else {
        if (probe.status === 206) {
          await this.discard(probe);
          probe = await this.request(
            item.url,
            { headers: { ...item.headers, "Accept-Encoding": "identity" } },
            signal,
          );
          if (probe.status !== 200) {
            await this.discard(probe);
            throw new Error("无法回退单连接");
          }
          // A rejected range probe only describes the single requested byte, so
          // take the real file length from the full 200 response instead.
          total = Number(probe.headers.get("content-length") || 0) || 0;
          item.total = total;
          item.etag = null;
        }
        await stream(probe, null);
        if (total && item.received !== total)
          throw new Error("文件长度不一致，请重新下载");
      }
      if (signal.aborted) throw signal.reason;
      await handle.sync();
      await handle.close();
      job.handle = null;
      await fs.promises.rename(part, item.path);
      item.status = "completed";
      item.received = total || item.received;
      item.total = item.received;
      item.headers = {};
    } finally {
      if (job.handle) {
        await job.handle.close();
        job.handle = null;
      }
    }
  }
  async action(id, command) {
    if (this.shuttingDown && (command === "resume" || command === "retry"))
      throw new Error("浏览器正在退出，不能继续下载");
    const item = this.items.find((i) => i.id === id);
    if (!item) throw new Error("下载任务不存在");
    const job = this.running.get(id);
    if (command === "pause" || command === "remove") {
      if (["queued", "downloading"].includes(item.status)) {
        item.status = "paused";
        item.speed = 0;
      }
      if (job) {
        job.controller.abort(new Error("用户暂停"));
        await job.finished;
      }
      if (command === "remove") {
        this.items = this.items.filter((i) => i.id !== id);
        await fs.promises.rm(`${item.path}.part`, { force: true });
      }
    } else if (
      (command === "resume" || command === "retry") &&
      (command === "retry"
        ? item.status === "failed"
        : ["paused", "failed"].includes(item.status))
    ) {
      item.status = "queued";
      item.speed = 0;
      delete item.error;
      this.pump();
    }
    this.persist(true);
    return null;
  }
  shutdown() {
    if (this.shutdownPromise) return this.shutdownPromise;
    this.shuttingDown = true;
    // Mark the entire queue before aborting any task. Settling a task must not
    // start a previously queued download while the application is closing.
    for (const item of this.items)
      if (["downloading", "queued"].includes(item.status)) item.status = "paused";
    const jobs = [...this.running.values()];
    for (const job of jobs) job.controller.abort(new Error("浏览器正在退出"));
    this.persist(true);
    this.shutdownPromise = Promise.allSettled(jobs.map((job) => job.finished)).then(() => {
      this.persist(true);
    });
    return this.shutdownPromise;
  }
}
module.exports = { DownloadManager };
