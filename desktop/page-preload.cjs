// Runs at document-start in the isolated preload world before any page script.
// Never exposes a native bridge to the page.
const { ipcRenderer, webFrame } = require("electron");

try {
  const localCredentialPage = location.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname);
  if (window === window.top && (location.protocol === 'https:' || localCredentialPage)) {
    const monitor = ipcRenderer.sendSync('mica:credential-monitor', location.href);
    if (monitor && typeof monitor.program === 'string' && monitor.program) {
      // This locally bundled program runs in the isolated preload closure. No page bridge or secret global.
      let enabled = monitor.enabled === true;
      ipcRenderer.on('mica:credential-policy', (_event, value) => { enabled = value === true; });
      new Function('report', 'enabled', monitor.program)(value => ipcRenderer.sendSync('mica:credential-submitted', value), () => enabled);
    }
  }
} catch { /* Password monitoring never prevents a website from loading. */ }

// Electron 45 maps Clipboard API write requests onto the "clipboard-read"
// permission channel. Granting that channel would also expose reading the
// user's clipboard, so writeText falls back to Chromium's native editing copy
// command (which enforces a real user gesture) instead of relaxing read access.
const CLIPBOARD_FALLBACK = `(() => {
  try {
    if (!navigator.clipboard || typeof navigator.clipboard.writeText !== 'function') return;
    if (navigator.clipboard.writeText.__micaWrapped) return;
    const nativeWrite = navigator.clipboard.writeText.bind(navigator.clipboard);
    const wrapped = async (text) => {
      const value = String(text == null ? '' : text);
      try { await nativeWrite(value); return; } catch (failure) {
        try {
          const area = document.createElement('textarea');
          area.value = value;
          area.setAttribute('readonly', '');
          area.style.cssText = 'position:fixed;top:-9999px;left:-9999px;opacity:0;';
          (document.body || document.documentElement).appendChild(area);
          area.select();
          const ok = document.execCommand('copy');
          area.remove();
          if (ok) return;
        } catch {}
        throw failure;
      }
    };
    wrapped.__micaWrapped = true;
    Object.defineProperty(navigator.clipboard, 'writeText', { value: wrapped, configurable: true, writable: true });
  } catch {}
})();`;

try {
  if (window.top === window.self && window.location && /^https?:\/\//.test(window.location.href)) {
    webFrame.executeJavaScript(CLIPBOARD_FALLBACK, false).catch(() => {});
  }
} catch {}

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
