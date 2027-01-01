// Scope decisions to the native page's exact origin, never a renderer-supplied host.
function webOrigin(value) {
  if (typeof value !== 'string') return '';
  try {
    const url = new URL(value);
    if (!['http:', 'https:'].includes(url.protocol) || url.username || url.password) return '';
    return url.origin;
  } catch { return ''; }
}

function isClipboardWritePermission(permission) {
  return permission === 'clipboard-write' || permission === 'clipboard-sanitized-write';
}
function samePage(before, after) {
  return !!after && before.tab === after.tab && before.owner === after.owner &&
    before.wc === after.wc && before.frame === after.frame && before.url === after.url &&
    before.revision === after.revision && before.viewport === after.viewport;
}

class SiteControls {
  #session;
  #modes = new Map();
  #pending = null;

  constructor({ activeTab, getWindow, dialog, changed, getRevision, fullscreen = () => false }) {
    this.getRevision = getRevision;
    this.activeTab = activeTab;
    this.getWindow = getWindow;
    this.dialog = dialog;
    this.changed = changed;
    this.fullscreen = fullscreen;
  }

  configure(ses) {
    if (this.#session && this.#session !== ses) throw new Error('不能跨会话共享站点权限');
    this.#session = ses;
    ses.setPermissionCheckHandler((wc, permission, requestingOrigin, details) => {
      if (isClipboardWritePermission(permission)) return true;
      if (permission === 'fullscreen') return this.fullscreen(wc, details, requestingOrigin);
      if (this.#pending) return false;
      const page = this.#mediaPage(wc, permission, details);
      return !!page && webOrigin(requestingOrigin) === page.origin && this.#modes.get(page.origin) === 'allow';
    });
    ses.setPermissionRequestHandler((wc, permission, reply, details) => {
      if (isClipboardWritePermission(permission)) return reply(true);
      if (permission === 'fullscreen') return reply(this.fullscreen(wc, details));
      const page = this.#mediaPage(wc, permission, details);
      if (!page || this.#pending) return reply(false);
      const mode = this.#modes.get(page.origin);
      if (mode) return reply(mode === 'allow');
      return this.#ask(page, details, reply);
    });
  }

  #page(tab, requireActive = true) {
    try {
      if (!tab || tab.isPrivate || tab.error || (requireActive && tab !== this.activeTab())) return null;
      const owner = this.getWindow();
      const wc = tab.view?.webContents;
      if (!owner || owner.isDestroyed() || !wc || wc === owner.webContents || wc.isDestroyed() ||
          !this.#session || wc.session !== this.#session || wc.isLoadingMainFrame()) return null;
      const url = wc.getURL();
      const origin = webOrigin(url);
      const frame = wc.mainFrame;
      if (!origin || url !== tab.url || !frame || frame.detached || frame.origin !== origin) return null;
      return { tab, owner, wc, frame, url, origin, revision: tab.documentRevision ?? 0, viewport: this.getRevision() };
    } catch { return null; } // A native view can disappear during teardown.
  }

  #mediaPage(wc, permission, details) {
    if (permission !== 'media' || !wc || details?.isMainFrame !== true || details.embeddingOrigin !== undefined)
      return null;
    const tab = this.activeTab();
    if (tab?.view?.webContents !== wc || !tab.visible) return null;
    const page = this.#page(tab);
    if (!page || !page.origin.startsWith('https://') ||
        webOrigin(details.requestingUrl) !== page.origin ||
        (details.securityOrigin !== undefined && webOrigin(details.securityOrigin) !== page.origin)) return null;
    try {
      if (page.owner.isMinimized() || !page.owner.isVisible() || !page.owner.isFocused()) return null;
    } catch { return null; }
    const validType = type => type === 'audio' || type === 'video';
    const types = details.mediaTypes;
    if ((details.mediaType !== undefined && !validType(details.mediaType)) ||
        (types !== undefined && (!Array.isArray(types) || !types.length || !types.every(validType)))) return null;
    return page;
  }

  async #ask(page, details, reply) {
    // One modal at a time. Resetting to ask while it is open also invalidates its answer.
    const prompt = this.#pending = { origin: page.origin };
    let granted = false;
    try {
      const devices = details.mediaTypes?.map(t => t === 'audio' ? '麦克风' : '摄像头').join('和');
      const result = await this.dialog.showMessageBox(page.owner, {
        type: 'question', title: '网页摄像头与麦克风',
        message: `允许 ${page.origin} 在本次会话使用摄像头和麦克风？`,
        detail: `当前请求：${devices || '摄像头或麦克风'}。允许后，该来源的活动网页可使用两者，直到退出浏览器或更改权限。更改权限不会停止现有采集，请关闭相关网页以停止。`,
        buttons: ['取消', '允许此会话'], defaultId: 0, cancelId: 0, noLink: true,
      });
      if (result?.response === 1 && !prompt.cancelled && samePage(page, this.#mediaPage(page.wc, 'media', details))) {
        this.#modes.set(page.origin, 'allow');
        granted = true;
      }
    } catch { /* Native confirmation unavailable: deny without remembering. */ }
    finally { this.#pending = null; }
    reply(granted);
    if (granted) this.changed();
  }

  status(tab) {
    const origin = this.#page(tab, false)?.origin;
    if (!origin?.startsWith('https://')) return 'denied';
    return this.#modes.get(origin) ?? 'ask';
  }

  set(tab, mode) {
    if (mode !== 'ask' && mode !== 'block') throw new Error('只能阻止或恢复询问');
    const origin = this.#page(tab)?.origin;
    if (!origin?.startsWith('https://')) throw new Error('仅当前普通 HTTPS 网页可更改媒体权限');
    if (this.#pending?.origin === origin) this.#pending.cancelled = true;
    if (mode === 'ask') this.#modes.delete(origin);
    else this.#modes.set(origin, mode);
    this.changed();
    return null;
  }

  async clear(tab, ses, isCurrent) {
    const page = this.#page(tab);
    if (!page || ses !== this.#session || isCurrent() !== true) throw new Error('当前普通网页已变化，请重新操作');
    if (this.#pending) throw new Error('请先完成当前的站点操作');
    this.#pending = {};
    try {
      const result = await this.dialog.showMessageBox(page.owner, {
        type: 'warning', title: '清理本站本地数据', message: `清理 ${page.origin} 的本地数据？`,
        detail: '将删除此来源的本地存储、IndexedDB、站点文件系统、Service Worker 和 Cache Storage，影响同源的所有普通标签页。离线内容和草稿可能丢失，无法撤销。\n不会删除 Cookie、HTTP 缓存、历史记录或站点权限，不保证退出登录。打开的网页可能再次写入数据。',
        buttons: ['取消', '清理'], defaultId: 0, cancelId: 0, noLink: true,
      });
      if (result?.response !== 1) return false;
      if (!samePage(page, this.#page(tab)) || isCurrent() !== true) throw new Error('网页已变化，未清理数据');
      // clearData({origins, dataTypes:['cookies']}) would also delete sibling sites' cookies.
      await ses.clearStorageData({
        origin: page.origin,
        storages: ['localstorage', 'indexdb', 'filesystem', 'serviceworkers', 'cachestorage'],
      });
      return true;
    } finally { this.#pending = null; }
  }
}

module.exports = { SiteControls };
