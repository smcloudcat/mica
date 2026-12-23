import { useCallback, useEffect, useLayoutEffect, useRef, useState } from 'react';
import { bridge } from './bridge';
import { webAddress } from './library';
import type { Snapshot } from './types';

const STORAGE = 'mica.site-icons.v1';
const LIMIT = 64;
type Icons = Record<string, string>;
const validIcon = (icon: unknown): icon is string => typeof icon === 'string' && icon.length <= 12000 &&
  /^data:image\/png;base64,iVBORw0KGgo[A-Za-z0-9+/]+={0,2}$/.test(icon);

function load(): Icons {
  try {
    const raw = localStorage.getItem(STORAGE);
    if (!raw || raw.length > 900000) return {};
    const data: unknown = JSON.parse(raw);
    if (!data || typeof data !== 'object' || Array.isArray(data)) return {};
    return Object.fromEntries(Object.entries(data).slice(-LIMIT).filter(([key, icon]) =>
      key.length <= 320 && webAddress(key)?.origin === key && validIcon(icon)));
  } catch { return {}; }
}

// Do not create an independent browsing log: only normal origins still listed
// in history can be stored. An icon can arrive before the corresponding visit.
export function useSiteIcons(state: Snapshot) {
  const [icons, setIcons] = useState<Icons>(load);
  const pending = useRef(new Map<string, {url:string; revision:number; icon:string}>());
  const [version, changed] = useState(0);
  useLayoutEffect(() => bridge.onEvent(event => {
    if (event.type !== 'siteIcon' || !validIcon(event.icon)) return;
    pending.current.set(event.tabId, { url:event.url, revision:event.documentRevision, icon:event.icon });
    changed(n => n + 1);
  }), []);
  const history = useRef({ revision:-1, origins:new Set<string>() });
  useLayoutEffect(() => {
    if (!state.activeId) return;
    if (history.current.revision !== state.historyRevision) {
      const origins = new Set<string>();
      for (const item of state.history) {
        const origin = webAddress(item.url)?.origin;
        if (origin) origins.add(origin);
      }
      history.current = { revision:state.historyRevision, origins };
    }
    const { origins } = history.current;
    const entries = new Map(Object.entries(icons).filter(([key]) => origins.has(key)));
    let dirty = entries.size !== Object.keys(icons).length;
    for (const [id, event] of pending.current) {
      const tab = state.tabs.find(t => t.id === id);
      const origin = webAddress(event.url)?.origin;
      if (!tab || tab.isPrivate || tab.error || !origin || origin.length > 320 || (tab.documentRevision ?? 0) > event.revision) {
        pending.current.delete(id); continue;
      }
      if (tab.documentRevision !== event.revision || tab.url !== event.url || !origins.has(origin)) continue;
      pending.current.delete(id);
      if (entries.get(origin) === event.icon) continue;
      entries.delete(origin);
      entries.set(origin, event.icon);
      dirty = true;
    }
    if (dirty) setIcons(Object.fromEntries([...entries].slice(-LIMIT)));
  }, [state, version, icons]);
  useEffect(() => {
    try { localStorage.setItem(STORAGE, JSON.stringify(icons)); }
    catch { try { localStorage.removeItem(STORAGE); } catch { /* memory only */ } }
  }, [icons]);
  const clearIcon = useCallback((origin: string) => {
    for (const [key,row] of pending.current) if (webAddress(row.url)?.origin === origin) pending.current.delete(key);
    setIcons(old => {
      if (!Object.hasOwn(old, origin)) return old;
      const next = { ...old }; delete next[origin]; return next;
    });
  }, []);
  return {icons, clearIcon};
}
