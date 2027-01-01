const crypto = require("node:crypto");
const net = require("node:net");
const fs = require("node:fs");
function requireTrue(value, code) { if (!value) throw new Error(code); }
function safeError(error) {
  const allowed = new Set([
    "ECONNRESET", "ETIMEDOUT", "ENOTFOUND", "ECONNREFUSED", "EAI_AGAIN",
    "ERR_CERT_AUTHORITY_INVALID", "ERR_CERT_DATE_INVALID", "MISSING_PRIVATE_SUBSCRIPTION",
    "PAGE_TIMEOUT", "PAGE_NAVIGATION_FAILED", "WEB_BRIDGE_ISOLATION_FAILED",
    "INVALID_TRACE_BODY", "TRACE_RESPONSE_NOT_VERIFIED", "CONTROLLER_SELECTION_MISMATCH",
    "CONTROLLER_TRAFFIC_NOT_OBSERVED", "PROXIED_DOWNLOAD_FAILED", "PROXIED_DOWNLOAD_TIMEOUT",
    "DOWNLOAD_EGRESS_MISMATCH", "PRIVATE_PROXY_TEST_FAILED",
    "DISCONNECT_FAILED", "SWITCH_FAILED",
  ]);
  if (allowed.has(error?.code)) return error.code;
  if (allowed.has(error?.message)) return error.message;
  if (/解密失败|需要解密密码/.test(error?.message || "")) return "DECRYPTION_FAILED";
  if (/节点链接格式/.test(error?.message || "")) return "UNSUPPORTED_URI";
  if (/节点类型/.test(error?.message || "")) return "UNSUPPORTED_PROTOCOL";
  if (/Clash YAML|proxies 节点/.test(error?.message || "")) return "INVALID_PROFILE";
  if (/关闭证书校验/.test(error?.message || "")) return "UNSAFE_TLS";
  const status = /HTTP (\d{3})/.exec(error?.message || "");
  if (status) return `HTTP_${status[1]}`;
  if (/超时|timed?\s*out|timeout/i.test(error?.message || "")) return "REQUEST_TIMEOUT";
  if (/ECONNRESET|socket hang up/i.test(error?.message || "")) return "ECONNRESET";
  return "NETWORK_OR_VALIDATION_FAILURE";
}
async function deadline(promise, timeout, code, cancel = () => {}) {
  let timer;
  try { return await Promise.race([promise, new Promise((_, reject) => { timer = setTimeout(() => { cancel(); reject(new Error(code)); }, timeout); })]); }
  finally { clearTimeout(timer); }
}
function trace(text) {
  requireTrue(typeof text === "string" && text.length < 32768, "INVALID_TRACE_BODY");
  const result = Object.fromEntries(text.trim().split(/\r?\n/).map(line => { const i = line.indexOf("="); return i < 1 ? ["", ""] : [line.slice(0, i), line.slice(i + 1)]; }));
  requireTrue(net.isIP(result.ip || "") > 0 && result.h === "www.cloudflare.com", "TRACE_RESPONSE_NOT_VERIFIED");
  return result;
}
async function run(context) {
  const { dispatch, activeTab, navigateTab, partition, controller, downloads, profileById } = context;
  let source = context.subscription;
  let password = context.password || "";
  delete context.subscription;
  delete context.password;
  requireTrue(typeof source === "string" && source.startsWith("https://"), "MISSING_PRIVATE_SUBSCRIPTION");
  let profileId, testDownloadId;
  const report = { platform: "windows", mode: "private-live-proxy", version: context.version, importAccepted: false, attempts: [], passed: false };
  let stage = "import";
  const tab = activeTab();
  async function pageTrace() {
    const url = `https://www.cloudflare.com/cdn-cgi/trace?mica_test=${crypto.randomUUID()}`;
    await deadline(navigateTab(tab, url), 25000, "PAGE_TIMEOUT", () => tab.view?.webContents.stop());
    requireTrue(!tab.error && tab.view.webContents.getURL() === url, "PAGE_NAVIGATION_FAILED");
    const isolation = await tab.view.webContents.executeJavaScript("typeof window.mica");
    requireTrue(isolation === "undefined", "WEB_BRIDGE_ISOLATION_FAILED");
    return trace(await tab.view.webContents.executeJavaScript("document.body.innerText"));
  }
  try {
    try {
      const profile = await dispatch("importProfile", { name: "Private subscription test", url: source, password });
      profileId = profile.id;
    } finally { source = null; password = null; }
    const profile = profileById(profileId);
    report.importAccepted = true;
    report.nodeCount = profile.nodes.length;
    report.excludedUnsafeTls = profile.excludedUnsafeTls || 0;
    report.types = profile.nodes.reduce((out, node) => { out[node.type] = (out[node.type] || 0) + 1; return out; }, {});
    stage = "direct-baseline";
    let baseline = null;
    try { baseline = await pageTrace(); report.directBaselineVerified = true; }
    catch (error) { report.directBaselineVerified = false; report.directBaselineFailure = safeError(error); }
    await navigateTab(tab, "mica://newtab");
    for (let index = 0; index < Math.min(profile.nodes.length, 3); index++) {
      const attempt = { index, type: profile.nodes[index].type, passed: false };
      report.attempts.push(attempt);
      stage = "connect";
      try {
        if (context.snapshot().proxy.enabled) {
          stage = "select-node";
          await dispatch("selectNode", { node: profile.nodes[index].name });
          requireTrue(context.snapshot().proxy.node === profile.nodes[index].name, "SWITCH_FAILED");
          attempt.switched = true;
        } else {
          await context.startCore(profile, profile.nodes[index].name);
        }
        await partition.closeAllConnections();
        const selected = await controller("GET", "/proxies/Mica");
        requireTrue(selected.now === profile.nodes[index].name, "CONTROLLER_SELECTION_MISMATCH");
        const before = await controller("GET", "/connections");
        stage = "native-web-page";
        const proxied = await pageTrace();
        attempt.pageVerified = true;
        attempt.webBridgeIsolated = true;
        attempt.egressChanged = baseline ? baseline.ip !== proxied.ip : null;
        const after = await controller("GET", "/connections");
        requireTrue(Number(after.downloadTotal || 0) > Number(before.downloadTotal || 0), "CONTROLLER_TRAFFIC_NOT_OBSERVED");
        attempt.controllerTrafficIncreased = true;
        stage = "download";
        testDownloadId = await context.addDownload(`https://www.cloudflare.com/cdn-cgi/trace?mica_download=${crypto.randomUUID()}`);
        let item;
        await new Promise((resolve, reject) => {
          let poll;
          const timeout = setTimeout(() => finish(new Error("PROXIED_DOWNLOAD_TIMEOUT")), 30000);
          function finish(error) { clearInterval(poll); clearTimeout(timeout); error ? reject(error) : resolve(); }
          poll = setInterval(() => {
            item = downloads.items.find(x => x.id === testDownloadId);
            if (item?.status === "completed") finish();
            else if (!item || item.status === "failed" || item.status === "paused") finish(new Error("PROXIED_DOWNLOAD_FAILED"));
          }, 100);
        });
        const downloaded = trace(fs.readFileSync(item.path, "utf8"));
        requireTrue(downloaded.ip === proxied.ip, "DOWNLOAD_EGRESS_MISMATCH");
        attempt.downloadVerified = true;
        attempt.downloadMatchesPageEgress = true;
        attempt.passed = true;
        report.passed = true;
        if (attempt.switched) { report.switchVerified = true; break; }
      } catch (error) { attempt.stage = stage; attempt.failure = safeError(error); }
      finally {
        if (testDownloadId) {
          const item = downloads.items.find(x => x.id === testDownloadId);
          await downloads.action(testDownloadId, "remove").catch(() => {});
          if (item?.path) fs.rmSync(item.path, { force: true });
          testDownloadId = null;
        }
        await navigateTab(tab, "mica://newtab").catch(() => {});
        await partition.closeAllConnections();
      }
    }
    stage = "disconnect";
    await dispatch("disconnectProxy", {});
    report.disconnectVerified = !context.snapshot().proxy.enabled && !context.snapshot().proxy.node;
    requireTrue(report.disconnectVerified, "DISCONNECT_FAILED");
  } catch (error) { report.stage = stage; report.failure = safeError(error); }
  finally {
    source = null;
    let clean = true;
    try { await context.stopCore(); } catch { clean = false; }
    try { if (profileId) await dispatch("removeProfile", { id: profileId }); } catch { clean = false; }
    report.privateProfileRemoved = clean;
    report.passed = report.passed && clean && report.disconnectVerified === true && (report.nodeCount === 1 || report.switchVerified === true);
  }
  console.log("MICA_PRIVATE_LIVE_RESULT " + JSON.stringify(report));
  if (!report.passed) throw new Error("PRIVATE_PROXY_TEST_FAILED");
  return report;
}
module.exports = { run, safeError, trace };
