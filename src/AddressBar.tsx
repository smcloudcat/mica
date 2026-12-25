import { useLayoutEffect, useMemo, useRef, useState, type RefObject, type ReactNode } from 'react';
import { ArrowUpRight, Clock3, Layers, Search, Star } from 'lucide-react';
import type { Snapshot } from './types';
import { completionFor, suggestions, type Suggestion } from './library';

export default function AddressBar({ state, inputRef, leading, children, navigate, switchTo, onOpen, onManageQueries }: {
  state: Snapshot;
  inputRef: RefObject<HTMLInputElement | null>;
  leading: ReactNode;
  children: ReactNode;
  navigate: (text: string) => void;
  switchTo: (item: Suggestion) => void;
  onOpen: (open: boolean) => void;
  onManageQueries?: () => void;
}) {
  const active = state.tabs.find(t => t.id === state.activeId);
  const address = active && active.url !== 'mica://newtab' ? active.url : '';
  const [draft, setDraft] = useState<string | null>(null);
  const [selected, setSelected] = useState<string | null>(null);
  const [composing, setComposing] = useState(false);
  const list = useRef<HTMLDivElement>(null);
  // Only search after the user types, not when the URL updates or Ctrl+L selects it.
  // 依赖只取检索真正用到的切片：下载进度等增量更新不改变这些引用，联想保持缓存。
  const view = useMemo(() => ({
    activeId: state.activeId, tabs: state.tabs, bookmarks: state.bookmarks, history: state.history,
    searchQueries: state.searchQueries, bookmarkRevision: state.bookmarkRevision, historyRevision: state.historyRevision,
  }), [state.activeId, state.tabs, state.bookmarks, state.history, state.searchQueries, state.bookmarkRevision, state.historyRevision]);
  const items = useMemo(() => draft === null || composing ? [] : suggestions(draft, view), [draft, composing, view]);
  const open = items.length > 0;
  const itemKey = (item: Suggestion) => item.source + ':' + (item.tabId ?? '') + ':' + item.url + ':' + (item.query ?? '');
  const index = items.findIndex(row => itemKey(row) === selected);
  useLayoutEffect(() => { onOpen(open); return () => onOpen(false); }, [open, onOpen]);
  useLayoutEffect(() => {
    if (index >= 0) list.current?.children[index]?.scrollIntoView({block:'nearest'});
  }, [index]);
  const reset = () => { setDraft(null); setSelected(null); setComposing(false); };
  function choose(item?: Suggestion) {
    const value = draft ?? address;
    reset();
    inputRef.current?.blur();
    if (item?.tabId) switchTo(item);
    else navigate(item?.query || item?.url || value);
  }
  return <form className="address-bar" onSubmit={event => {
    event.preventDefault();
    if (!composing) choose(items[index]);
  }}>
    {leading}
    <input ref={inputRef} role="combobox" aria-expanded={open} aria-autocomplete="list"
      aria-controls={open ? 'address-matches' : undefined} aria-activedescendant={index < 0 ? undefined : `address-match-${index}`}
      autoComplete="off" autoCorrect="off" spellCheck={false} autoCapitalize="off" enterKeyHint="go"
      aria-label="地址栏" placeholder="搜索，或输入网址" maxLength={8192}
      value={draft ?? address}
      onChange={e => { setDraft(e.target.value); setSelected(null); }}
      onFocus={e => e.currentTarget.select()} onBlur={reset}
      onCompositionStart={() => { setComposing(true); setSelected(null); }} onCompositionEnd={() => setComposing(false)}
      onKeyDown={e => {
        if (composing || e.nativeEvent.isComposing || e.keyCode === 229) return;
        if (e.key === 'Escape') {
          e.preventDefault(); e.stopPropagation(); reset(); e.currentTarget.blur();
        } else if (e.key === 'Tab' && !e.shiftKey && open) {
          const completed = completionFor(draft ?? '', items);
          if (completed) { e.preventDefault(); setDraft(completed); setSelected(null); }
        } else if (open && (e.key === 'ArrowDown' || e.key === 'ArrowUp')) {
          e.preventDefault();
          const next = e.key === 'ArrowDown' ? (index + 1) % items.length : index <= 0 ? items.length - 1 : index - 1;
          setSelected(itemKey(items[next]));
        } else if (e.key === 'Enter' && index >= 0) {
          e.preventDefault(); choose(items[index]);
        }
      }} />
    {children}
    {open && <div className="address-menu" data-testid="address-menu" onMouseDown={event => event.preventDefault()}>
      <div className="address-caption">{draft === '' ? '最近搜索' : '本机匹配'} <span>仅搜索普通标签、收藏、历史和搜索记录 · Tab 可补全</span></div>
      <div role="listbox" aria-label="本机匹配" ref={list} id="address-matches">
        {items.map((item, i) => {
          const Icon = item.source === 'query' ? Search : item.tabId ? Layers : item.source === 'bookmark' ? Star : Clock3;
          return <button type="button" role="option" key={itemKey(item)} tabIndex={-1} aria-selected={index === i}
            id={`address-match-${i}`} data-source={item.source} onClick={() => choose(item)}>
            <Icon size={16} /><span><strong dir="auto">{item.title}</strong>{item.source !== 'query' && <small dir="ltr">{item.url}</small>}</span>
            <em>{item.source === 'query' ? '历史搜索' : item.tabId ? '切换标签' : item.source === 'bookmark' ? '收藏' : '历史'}</em><ArrowUpRight size={14} />
          </button>;
        })}
      </div>
      {onManageQueries && <button type="button" className="address-manage" data-testid="address-manage-queries"
        onClick={() => { reset(); inputRef.current?.blur(); onManageQueries(); }}>
        <Search size={14}/>管理搜索记录<ArrowUpRight size={13} />
      </button>}
    </div>}
  </form>;
}
