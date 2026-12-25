import { useLayoutEffect, useMemo, useRef, useState } from 'react';
import { ArrowRight, ArrowUpRight, Clock3, Layers, Search, Star } from 'lucide-react';
import { completionFor, suggestions, type Suggestion } from './library';
import type { Snapshot } from './types';

const itemKey = (item: Suggestion) =>
  `${item.source}:${item.tabId ?? ''}:${item.url}:${item.query ?? ''}`;

export default function HeroSearch({ state, search, setSearch, navigate, switchTo, engine, onManageQueries }: {
  switchTo: (item: Suggestion) => void;
  state: Snapshot;
  search: string;
  setSearch: (value: string) => void;
  navigate: (value: string) => void;
  engine: string;
  onManageQueries?: () => void;
}) {
  const [focused, setFocused] = useState(false);
  const [dismissed, setDismissed] = useState(false);
  const [selected, setSelected] = useState<string | null>(null);
  const [composing, setComposing] = useState(false);
  const inputRef = useRef<HTMLInputElement>(null);
  const listRef = useRef<HTMLDivElement>(null);
  // 与地址栏相同：只依赖检索用到的资料切片和修订号，下载等增量事件不触发重算。
  const view = useMemo(() => ({
    activeId: state.activeId, tabs: state.tabs, bookmarks: state.bookmarks, history: state.history,
    searchQueries: state.searchQueries, bookmarkRevision: state.bookmarkRevision, historyRevision: state.historyRevision,
  }), [state.activeId, state.tabs, state.bookmarks, state.history, state.searchQueries, state.bookmarkRevision, state.historyRevision]);
  const items = useMemo(
    () => focused && !composing && !dismissed ? suggestions(search, view) : [],
    [focused, composing, dismissed, search, view],
  );
  const index = items.findIndex(row => itemKey(row) === selected);
  const open = items.length > 0;
  useLayoutEffect(() => {
    if (index >= 0) listRef.current?.children[index]?.scrollIntoView({ block: 'nearest' });
  }, [index]);

  function choose(item?: Suggestion) {
    const value = (item?.query || item?.url || search).trim();
    setFocused(false); setDismissed(false); setSelected(null); setComposing(false);
    inputRef.current?.blur();
    if (item?.tabId) switchTo(item);
    else if (value) navigate(value);
  }

  return <form className="hero-search" role="search" onSubmit={event => {
    event.preventDefault();
    if (!composing) choose(items[index]);
  }}>
    <Search size={20} />
    <input ref={inputRef} aria-label="搜索世界" placeholder={`用 ${engine} 搜索或输入网址`} value={search}
      enterKeyHint="search" data-testid="hero-search-input" role="combobox" aria-expanded={open}
      aria-autocomplete="list" aria-controls={open ? 'hero-matches' : undefined}
      aria-activedescendant={index < 0 ? undefined : `hero-match-${index}`}
      autoComplete="off" autoCorrect="off" autoCapitalize="off" spellCheck={false}
      onFocus={() => { setFocused(true); setDismissed(false); }}
      onBlur={() => { setFocused(false); setDismissed(false); setSelected(null); }}
      onChange={event => { setSearch(event.target.value); setSelected(null); setDismissed(false); setFocused(true); }}
      onCompositionStart={() => { setComposing(true); setSelected(null); }}
      onCompositionEnd={() => setComposing(false)}
      onKeyDown={event => {
        if (composing || event.nativeEvent.isComposing || event.keyCode === 229) return;
        if (event.key === 'Escape') {
          event.preventDefault(); event.stopPropagation();
          if (dismissed) inputRef.current?.blur();
          else { setDismissed(true); setSelected(null); }
        } else if (event.key === 'Tab' && !event.shiftKey && open) {
          const completed = completionFor(search, items);
          if (completed) { event.preventDefault(); setSearch(completed); setSelected(null); }
        } else if (open && (event.key === 'ArrowDown' || event.key === 'ArrowUp')) {
          event.preventDefault();
          const next = event.key === 'ArrowDown' ? (index + 1) % items.length : index <= 0 ? items.length - 1 : index - 1;
          setSelected(itemKey(items[next]));
        } else if (event.key === 'Enter' && index >= 0) {
          event.preventDefault(); choose(items[index]);
        }
      }} />
    <button type="submit" aria-label="开始搜索"><ArrowRight size={19} /></button>
    {open && <div className="address-menu hero-menu" data-testid="hero-menu" onMouseDown={event => event.preventDefault()}>
      <div className="address-caption">{search.trim() ? '历史搜索快速输入' : '最近搜索'} <span>Tab 补全 · 上下键选择</span></div>
      <div role="listbox" aria-label="搜索与本机匹配" ref={listRef} id="hero-matches">
        {items.map((item, i) => {
          const Icon = item.source === 'query' ? Search : item.tabId ? Layers : item.source === 'bookmark' ? Star : Clock3;
          return <button type="button" role="option" key={itemKey(item)} tabIndex={-1} aria-selected={index === i}
            id={`hero-match-${i}`} data-source={item.source} onClick={() => choose(item)}>
            <Icon size={16} /><span><strong dir="auto">{item.title}</strong>{item.source !== 'query' && <small dir="ltr">{item.url}</small>}</span>
            <em>{item.source === 'query' ? '历史搜索' : item.tabId ? '切换标签' : item.source === 'bookmark' ? '收藏' : '历史'}</em><ArrowUpRight size={14} />
          </button>;
        })}
      </div>
      {onManageQueries && <button type="button" className="address-manage" data-testid="hero-manage-queries"
        onClick={() => { setFocused(false); setDismissed(false); setSelected(null); inputRef.current?.blur(); onManageQueries(); }}>
        <Search size={14}/>管理搜索记录<ArrowUpRight size={13} />
      </button>}
    </div>}
  </form>;
}
