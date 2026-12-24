// Runs at document-start in the isolated preload world before any page script.
// Only the narrow userscript IPC is used; nothing is exposed to the page.
const { ipcRenderer, webFrame } = require("electron");
try {
  if (window.top !== window.self) throw new Error("frame");
  const href = window.location && window.location.href;
  if (typeof href !== "string" || !/^https?:\/\//.test(href)) throw new Error("scheme");
  const code = ipcRenderer.sendSync("mica:userscript-start", href);
  if (typeof code === "string" && code) {
    const result = webFrame.executeJavaScript(code, false);
    if (result && typeof result.catch === "function") result.catch(() => {});
  }
} catch {
  // Missing IPC or a non-HTTP document never blocks page loading.
}
