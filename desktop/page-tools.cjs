// Only the trusted chrome may select a page by its exact document and viewport.
// A tab ID alone is not sufficient after a reload or A -> B -> A switching.
function currentPage(tab, viewportRevision, payload) {
  const wc = tab?.view?.webContents;
  if (!tab || tab.error || !wc || wc.isDestroyed() || !siteOf(tab.url) ||
      tab.id !== payload.tabId || viewportRevision !== payload.viewportRevision ||
      (tab.documentRevision ?? 0) !== payload.documentRevision ||
      tab.url !== payload.expectedUrl || wc.getURL() !== tab.url || wc.isLoadingMainFrame?.())
    throw new Error('网页已变化或正在加载，请稍后重试');
  return wc;
}

function siteOf(url) {
  try {
    const parsed = new URL(url);
    if (!['https:', 'http:'].includes(parsed.protocol) || parsed.username || parsed.password) return '';
    return parsed.hostname.toLowerCase().replace(/\.+$/, '');
  } catch { return ''; }
}

const MAX_SITES = 200;
const validZoom = n => Number.isInteger(n) && n >= 50 && n <= 200 && n % 10 === 0;
class SiteZoom {
  constructor(records = []) {
    this.sites = new Map();
    if (!Array.isArray(records)) return;
    for (const row of records.slice(-MAX_SITES)) {
      if (!Array.isArray(row) || row.length !== 2) continue;
      const [host, zoom] = row;
      if (typeof host === 'string' && host && host.length <= 253 && host === siteOf(`https://${host}/`) &&
          validZoom(zoom) && zoom !== 100) this.sites.set(host, zoom);
    }
  }
  get(url) { return this.sites.get(siteOf(url)) ?? 100; }
  update(url, zoom, persist) {
    const host = siteOf(url);
    if (!host || host.length > 253 || !validZoom(zoom)) throw new Error('网站或缩放比例无效');
    const next = new Map(this.sites);
    next.delete(host);
    if (zoom !== 100) next.set(host, zoom);
    if (next.size > MAX_SITES) next.delete(next.keys().next().value);
    if (persist) persist([...next]);
    this.sites = next;
  }
  apply(tab) {
    const wc = tab.view?.webContents;
    if (!wc || wc.isDestroyed() || !siteOf(tab.url) || wc.getURL() !== tab.url) return;
    const factor = this.get(tab.url) / 100;
    if (Math.abs(wc.getZoomFactor() - factor) > 0.0001) wc.setZoomFactor(factor);
  }
}

// Do not attach the query, token or native find request to a tab snapshot.
class PageFind {
  constructor(send) { this.send = send; this.pending = null; }
  stop(tab, token) {
    const pending = this.pending;
    if (!pending || pending.tab !== tab || (token !== undefined && token !== pending.token)) return;
    this.pending = null;
    if (!pending.wc.isDestroyed()) pending.wc.stopFindInPage('clearSelection');
  }
  search(tab, wc, { token, query, direction }) {
    if (typeof token !== 'string' || !/^[a-zA-Z0-9-]{1,64}$/.test(token) ||
        typeof query !== 'string' || !query.length || query.length > 200 ||
        !['start', 'next', 'previous'].includes(direction)) throw new Error('查找参数无效');
    const start = direction === 'start';
    if (start) this.stop(this.pending?.tab);
    else if (this.pending?.tab !== tab || this.pending.token !== token || this.pending.query !== query)
      throw new Error('查找已结束，请重新输入');
    const id = wc.findInPage(query, { forward: direction !== 'previous', findNext: start });
    this.pending = { id, wc, tab, token, query };
  }
  found(tab, result) {
    const pending = this.pending;
    if (!pending || pending.tab !== tab || pending.id !== result.requestId || !result.finalUpdate) return;
    this.send({ type: 'findResult', tabId: tab.id, token: pending.token,
      total: result.matches, active: result.matches > 0 ? result.activeMatchOrdinal : 0 });
  }
}
module.exports = { currentPage, SiteZoom, PageFind };
