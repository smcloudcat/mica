const exitScript = "if(document.fullscreenElement)Document.prototype.exitFullscreen.call(document).catch(()=>{});";

function webOrigin(value) {
  try {
    const url = new URL(value);
    return ['http:', 'https:'].includes(url.protocol) && !url.username && !url.password ? url.origin : '';
  } catch { return ''; }
}

class PageFullscreen {
  constructor({ activeTab, getWindow, running, changed }) {
    this.activeTab = activeTab;
    this.getWindow = getWindow;
    this.running = running;
    this.changed = changed;
    this.current = null;
  }

  page(wc, expectedSession) {
    try {
      const tab = this.activeTab(), owner = this.getWindow();
      if (!this.running() || !tab?.visible || tab.error || tab.view?.webContents !== wc || !wc || wc.isDestroyed() ||
          !owner || owner.isDestroyed() || owner.webContents === wc || owner.isMinimized() || !owner.isVisible() ||
          (expectedSession && wc.session !== expectedSession)) return null;
      const url = wc.getURL(), origin = webOrigin(url), frame = wc.mainFrame;
      if (!origin || url !== tab.url || !frame || frame.detached || frame.origin !== origin) return null;
      return { tab, view: tab.view, wc, owner, origin };
    } catch { return null; }
  }

  permit(wc, details, requestingOrigin, expectedSession) {
    const page = this.page(wc, expectedSession), origin = webOrigin(details?.requestingUrl);
    if (!page || !origin || typeof details?.isMainFrame !== 'boolean' ||
        (requestingOrigin !== undefined && webOrigin(requestingOrigin) !== origin)) return false;
    // Chromium still enforces user activation and iframe Permissions Policy.
    // Match native live frames, not an origin supplied by the browser renderer.
    try {
      const frames = details.isMainFrame ? [wc.mainFrame] : wc.mainFrame.framesInSubtree.filter(frame => frame !== wc.mainFrame);
      return frames.some(frame => !frame.detached && frame.url === details.requestingUrl && frame.origin === origin);
    } catch { return false; }
  }

  enter(tab, view) {
    const page = this.page(view.webContents);
    if (!page || page.tab !== tab || page.view !== view) { this.exitDocument(view.webContents); return; }
    if (this.current?.view === view) return;
    this.exit();
    this.current = { ...page, wasFullscreen: page.owner.isFullScreen() };
    try {
      if (!this.current.wasFullscreen) page.owner.setFullScreen(true);
      view.webContents.focus();
      this.changed();
    } catch { this.exit(tab); }
  }

  bounds(tab) {
    const current = this.current;
    if (!current || current.tab !== tab || current.view !== tab.view) return null;
    const { width, height } = current.owner.getContentBounds();
    return { x: 0, y: 0, width, height };
  }

  exitDocument(wc) {
    try {
      if (!wc.isDestroyed()) void wc.executeJavaScriptInIsolatedWorld(619, [{ code: exitScript }]).catch(() => {});
    } catch { /* A retiring renderer cannot retain ownership of the native window. */ }
  }

  leave(tab, view) {
    if (this.current?.tab !== tab || this.current.view !== view) return false;
    return this.exit(tab, false);
  }

  exit(tab, exitDocument = true) {
    const current = this.current;
    if (!current || (tab && current.tab !== tab)) return false;
    this.current = null;
    if (exitDocument) this.exitDocument(current.wc);
    if (!current.owner.isDestroyed() && !current.wasFullscreen && current.owner.isFullScreen()) current.owner.setFullScreen(false);
    this.changed();
    return true;
  }
}

module.exports = { PageFullscreen };
