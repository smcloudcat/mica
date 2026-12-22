import type { NativeBridge, NativeEvent, Snapshot } from './types';
const listeners = new Set<(event: NativeEvent) => void>();
const pending = new Map<string, { resolve(value: unknown): void; reject(error: Error): void; timer: ReturnType<typeof setTimeout> }>();
let seq = 0;
if (window.MicaAndroid) {
  window.micaReceive = (raw) => {
    const msg = typeof raw === 'string' ? JSON.parse(raw) : raw;
    if ('requestId' in msg) {
      const request = pending.get(msg.requestId);
      if (!request) return;
      clearTimeout(request.timer); pending.delete(msg.requestId);
      if (msg.error) request.reject(new Error(msg.error)); else request.resolve(msg.result);
    } else for (const listener of listeners) listener(msg as NativeEvent);
  };
  window.mica = {
    invoke(action, payload = {}) {
      return new Promise((resolve, reject) => {
        const requestId = `r${++seq}`;
        const timer = setTimeout(() => { pending.delete(requestId); reject(new Error('操作超时，请重试')); }, 90000);
        pending.set(requestId, { resolve, reject, timer });
        window.MicaAndroid!.postMessage(JSON.stringify({ requestId, action, payload }));
      });
    },
    onEvent(listener) { listeners.add(listener); return () => listeners.delete(listener); },
  };
}
const previewState: Snapshot = {
  platform: 'preview', version: '0.1.0', tabs: [{ id: 'home', title: '新标签页', url: 'mica://newtab' }], activeId: 'home',
  bookmarks: [], history: [], downloads: [], profiles: [],
  proxy: { enabled: false, status: '未连接', coreAvailable: false },
  settings: { theme: 'light', connections: 8, searchEngine: 'bing', restoreSession: true },
};
const preview: NativeBridge = {
  async invoke(action, payload = {}) {
    if (action === 'snapshot') return structuredClone(previewState);
    if (action === 'viewport') return null;
    if (action === 'settings') previewState.settings = { ...previewState.settings, ...payload } as Snapshot['settings'];
    else if (action === 'newTab') { const id = crypto.randomUUID(); previewState.tabs.push({ id, title: '新标签页', url: 'mica://newtab' }); previewState.activeId = id; }
    else if (action === 'switchTab') previewState.activeId = String(payload.id);
    else if (action === 'closeTab') { previewState.tabs = previewState.tabs.filter(t => t.id !== payload.id); if (!previewState.tabs.length) previewState.tabs.push({ id: 'home', title: '新标签页', url: 'mica://newtab' }); if (!previewState.tabs.some(t => t.id === previewState.activeId)) previewState.activeId = previewState.tabs[0].id; }
    else throw new Error('这是界面预览。网页浏览、下载和代理请在 Mica Windows／Android 应用中使用。');
    for (const listener of listeners) listener({ type: 'snapshot', data: structuredClone(previewState) });
    return null;
  },
  onEvent(listener) { listeners.add(listener); return () => listeners.delete(listener); },
};
export const bridge = window.mica ?? preview;
export const isPreview = !window.mica;
