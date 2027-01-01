import type { NativeBridge, NativeEvent, Snapshot, UserScriptMetadata } from './types';
import { ActionError, actionError, nativeActionError } from './action-errors';
const listeners = new Set<(event: NativeEvent) => void>();
const pending = new Map<string, { action: string; resolve(value: unknown): void; reject(error: Error): void; timer: ReturnType<typeof setTimeout> }>();
let seq = 0;
if (window.MicaAndroid) {
  window.micaReceive = (raw) => {
    const msg = typeof raw === 'string' ? JSON.parse(raw) : raw;
    if ('requestId' in msg) {
      const request = pending.get(msg.requestId);
      if (!request) return;
      clearTimeout(request.timer); pending.delete(msg.requestId);
      // Gson omits null map values. Reserve undefined for a failed UI invocation.
      if (msg.error) request.reject(typeof msg.error === 'string' ? actionError(msg.error, request.action) : nativeActionError(msg.error, request.action));
      else request.resolve(msg.result ?? null);
    } else for (const listener of listeners) listener(msg as NativeEvent);
  };
  window.mica = {
    invoke(action, payload = {}) {
      return new Promise((resolve, reject) => {
        const requestId = `r${++seq}`;
        // Give the system file picker more time than an ordinary bridge call.
        const timer = setTimeout(() => { pending.delete(requestId); reject(new ActionError('TIMEOUT', action)); }, ['pickBookmarkFile','exportBookmarks','pickWallpaper','savePage','pickBackupFile','exportBackup','importCredentialCsv'].includes(action) ? 300000 : 90000);
        pending.set(requestId, { action, resolve, reject, timer });
        try {
          window.MicaAndroid!.postMessage(JSON.stringify({ requestId, action, payload }));
        } catch (error) {
          clearTimeout(timer);
          pending.delete(requestId);
          reject(error instanceof Error ? error : new Error(String(error)));
        }
      });
    },
    onEvent(listener) { listeners.add(listener); return () => listeners.delete(listener); },
  };
}
// 仅界面预览：?platform=android 让无原生环境的浏览器按 Android 外壳渲染，用于版式与截图核对（不模拟原生行为）。
const previewPlatform: 'android' | 'preview' =
  typeof location !== 'undefined' && new URLSearchParams(location.search).get('platform') === 'android' ? 'android' : 'preview';
const previewState: Snapshot = {
  platform: previewPlatform, version: '0.8.6', bookmarkRevision: -1, historyRevision: -1, searchQueryRevision: -1, credentialRevision: 0, credentialsLocked: false,
  tabs: [{ id: 'home', title: '新标签页', url: 'mica://newtab' }], activeId: 'home',
  privateAvailable: false,
  adBlock: { enabled: true, custom: [], allow: [], builtIn: 0 },
  bookmarks: [], history: [], searchQueries: [], credentials: [], downloads: [], profiles: [], scripts: [],
  proxy: { enabled: false, status: '未连接', coreAvailable: false },
  settings: { theme: 'system', connections: 8, searchEngine: 'bing', restoreSession: true, bookmarkBar: true, developerMode: false, webDebugging: false },
};
// UI-only demonstration: do not execute imported text or claim native validation.
function previewUserScript(source: unknown): UserScriptMetadata {
  if (typeof source !== 'string' || !source.trim()) throw new Error('请先填写脚本源码。');
  if (new TextEncoder().encode(source).byteLength > 256 * 1024) throw new Error('脚本源码不能超过 256 KiB。');
  const header = source.replace(/^\uFEFF/, '').match(/^\/\/\s*==UserScript==\s*\r?\n([\s\S]*?)\r?\n\/\/\s*==\/UserScript==/);
  if (!header) throw new Error('基础预览需要源码开头的标准 // ==UserScript== 元数据头。完整校验请使用原生应用。');
  const fields = new Map<string, string[]>();
  const allowed = new Set(['name', 'version', 'description', 'namespace', 'match', 'exclude-match', 'require', 'grant', 'run-at', 'noframes']);
  for (const line of header[1].split(/\r?\n/)) {
    if (!/^\/\//.test(line)) throw new Error('元数据头中的每行都应使用 // 注释。');
    const field = line.match(/^\/\/\s*@([\w-]+)(?:\s+(.*?))?\s*$/);
    if (!field) continue;
    const [, key, value = ''] = field;
    if (!allowed.has(key)) throw new Error(`基础预览不支持 @${key}；请使用轻量脚本格式。`);
    fields.set(key, [...(fields.get(key) ?? []), value.trim()]);
  }
  const name = fields.get('name')?.[0] ?? '';
  const matches = fields.get('match') ?? [];
  const excludeMatches = fields.get('exclude-match') ?? [];
  if (!name || !matches.length) throw new Error('请至少声明 @name 和一个 HTTP(S) @match。');
  if ([...matches, ...excludeMatches].some(pattern => !/^(?:https?|\*):\/\/[^\s/]+\/[^\s]*$/.test(pattern)))
    throw new Error('基础预览仅接受 HTTP(S) 匹配规则（如 https://example.com/*）。');
  const grants = fields.get('grant') ?? [];
  const supported = new Set(['none', 'GM_getValue', 'GM_setValue', 'GM_deleteValue', 'GM_addStyle', 'GM_addElement', 'GM_registerMenuCommand']);
  if (grants.some(value => !supported.has(value)) || new Set(grants).size !== grants.length)
    throw new Error('基础预览仅支持 none 或有限的 GM_* 子集，且不能重复声明。');
  if (grants.includes('none') && grants.length > 1)
    throw new Error('@grant none 不能与 GM_* 权限同时声明。');
  const runAt = fields.get('run-at')?.[0] ?? 'document-end';
  if (!['document-start', 'document-end', 'document-idle'].includes(runAt))
    throw new Error('仅支持 document-start、document-end 或 document-idle。');
  const requires = fields.get('require') ?? [];
  if (requires.length > 6) throw new Error('基础预览最多支持 6 条 @require。');
  for (const url of requires) {
    let parsed: URL;
    try { parsed = new URL(url); } catch { throw new Error('@require 需要完整的 HTTPS 地址。'); }
    if (parsed.protocol !== 'https:' || parsed.username || parsed.password || parsed.hash || url.length > 1024)
      throw new Error('基础预览仅支持不含凭据与片段的 HTTPS @require 地址。');
  }
  return { name, version: fields.get('version')?.[0] ?? '', description: fields.get('description')?.[0] ?? '',
    matches, excludeMatches, requires, grants: [...new Set(grants.filter(value => value !== 'none'))], runAt };
}
const preview: NativeBridge = {
  async invoke(action, payload = {}) {
    if (action === 'snapshot') return structuredClone(previewState);
    if (action === 'viewport') return null;
    if (action === 'newTab' && payload.isPrivate) throw new Error('界面预览不支持无痕隔离，请使用 Mica 原生应用。');
    if (action === 'previewUserScript') return previewUserScript(payload.source);
    if (['installUserScript', 'setUserScriptEnabled', 'removeUserScript'].includes(action))
      throw new Error('界面预览不会安装或运行脚本。请在 Mica Windows／Android 原生应用中确认权限并使用。');
    if (action === 'openDevTools') throw new Error('检查网页需要 Mica 原生应用；界面预览不提供原生诊断访问。');
    if (action === 'settings') {
      previewState.settings = { ...previewState.settings, ...payload } as Snapshot['settings'];
      if (!previewState.settings.developerMode) previewState.settings.webDebugging = false;
    }
    else if (action === 'newTab') {
      if (previewState.tabs.length >= 40) throw new Error('最多同时打开 40 个标签页');
      const id = crypto.randomUUID();
      previewState.tabs.push({ id, title: '新标签页', url: 'mica://newtab' });
      previewState.activeId = id;
    }
    else if (action === 'moveTab' || action === 'setTabPinned') {
      const list = previewState.tabs;
      const tab = list.find(item => item.id === payload.id);
      if (!tab) throw new Error('标签页已关闭');
      if (action === 'setTabPinned') {
        if (typeof payload.pinned !== 'boolean' || tab.isPrivate) throw new Error('无法固定标签页');
        if (!!tab.pinned === payload.pinned) return null;
        list.splice(list.indexOf(tab), 1);
        tab.pinned = payload.pinned;
        list.splice(list.filter(item => item.pinned).length, 0, tab);
      } else {
        const target = list.findIndex(item => item.id === payload.targetId);
        if (target < 0 || !!list[target].pinned !== !!tab.pinned || list[target] === tab) throw new Error('请选择同组的其他标签页');
        list.splice(list.indexOf(tab), 1);
        list.splice(target, 0, tab);
      }
    }
    else if (action === 'removeSearchQuery' || action === 'removeSearchQueries' || action === 'clearSearchQueries') {
      if (payload.revision !== previewState.searchQueryRevision) throw new Error('搜索记录已更新，请重试');
      if (action === 'clearSearchQueries') previewState.searchQueries = [];
      else {
        const indices = action === 'removeSearchQuery' ? [payload.index] : payload.indices;
        if (!Array.isArray(indices) || !indices.length || new Set(indices).size !== indices.length ||
            indices.some(i => !Number.isInteger(i) || i < 0 || i >= previewState.searchQueries.length))
          throw new Error('请重新选择搜索记录');
        const remove = new Set(indices);
        previewState.searchQueries = previewState.searchQueries.filter((_, i) => !remove.has(i));
      }
      previewState.searchQueryRevision++;
    }
    else if (action === 'fillCredential' || action === 'captureCredential')
      throw new Error('网页表单读取与填充需要 Mica 原生应用。');
    else if (action === 'saveCredential' || action === 'removeCredential' || action === 'copyCredential') {
      if (payload.revision !== previewState.credentialRevision && action !== 'copyCredential') throw new Error('密码本已更新，请重试');
      const list = previewState.credentials;
      if (action === 'saveCredential') {
        const input = (payload.credential ?? {}) as { id?: string; label?: string; url?: string; username?: string; note?: string };
        const id = input.id || crypto.randomUUID();
        const host = (() => { try { return new URL(String(input.url || '')).hostname; } catch { return ''; } })();
        const next = { id, label: input.label || host, url: String(input.url || ''), host, username: String(input.username || ''), note: String(input.note || ''), updated: Date.now() };
        const pos = list.findIndex(r => r.id === id);
        if (pos >= 0) list[pos] = next; else list.unshift(next);
        previewState.credentialRevision++;
        return { id };
      }
      if (action === 'removeCredential') {
        previewState.credentials = list.filter(r => r.id !== payload.id);
        previewState.credentialRevision++;
        return null;
      }
      throw new Error('界面预览不保存真实密码，请在 Mica 原生应用中使用。');
    }
    else if (action === 'switchTab') previewState.activeId = String(payload.id);
    else if (action === 'closeTab') { previewState.tabs = previewState.tabs.filter(t => t.id !== payload.id); if (!previewState.tabs.length) previewState.tabs.push({ id: 'home', title: '新标签页', url: 'mica://newtab' }); if (!previewState.tabs.some(t => t.id === previewState.activeId)) previewState.activeId = previewState.tabs[0].id; }
    else throw new Error('这是界面预览。网页浏览、下载和代理请在 Mica Windows／Android 应用中使用。');
    for (const listener of listeners) listener({ type: 'snapshot', data: structuredClone(previewState) });
    return null;
  },
  onEvent(listener) { listeners.add(listener); return () => listeners.delete(listener); },
};
const native = window.mica;
export const bridge: NativeBridge = native ? {
  async invoke(action, payload = {}) {
    try { return await native.invoke(action, payload); }
    catch (reason) { throw actionError(reason, action); }
  },
  onEvent(listener) { return native.onEvent(listener); },
} : preview;
export const isPreview = !window.mica;
export { previewPlatform };
