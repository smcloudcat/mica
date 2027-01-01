import { useEffect, useLayoutEffect, useMemo, useRef, useState, type KeyboardEvent } from 'react';
import {
  ArrowDown, ArrowUp, Globe2, LayoutGrid, LoaderCircle, LocateFixed, Moon, MoreHorizontal, Pin, PinOff,
  Plus, Search, Undo2, VenetianMask, Volume2, VolumeX, X,
} from 'lucide-react';
import { label, webAddress } from './library';
import { Button } from './ui';
import type { Snapshot, Tab } from './types';
import './tab-workspace.css';

type Props = {
  state: Snapshot;
  icons: Record<string, string>;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  onShowTab: () => void;
  onPrivate: () => void;
};
type SidebarProps = Props & { panelOpen: boolean; rail: boolean; onOverview: () => void };
const MAX_TABS = 40;

// Both surfaces use the same redacted labels, including tooltips and accessible names.
function visibleTabs(tabs: Tab[], privateMode: boolean, icons: Record<string,string>) {
  let privateCount = 0;
  return tabs.map((tab, index) => {
    const isPrivate = !!tab.isPrivate;
    if (isPrivate) privateCount++;
    const hidden = isPrivate && !privateMode;
    const home = !hidden && tab.url === 'mica://newtab';
    const title = hidden ? `无痕标签页 ${privateCount}` : label(tab.title || '', 160) ||
      (home ? '新标签页' : tab.loading ? '正在加载…' : '未命名页面');
    const site = hidden ? '切换后查看网站' : home ? 'Mica 起始页' : webAddress(tab.url)?.hostname || '网页';
    const url = isPrivate || home ? null : webAddress(tab.url);
    const icon = url ? icons[url.origin] : undefined;
    const sleeping = !!tab.sleeping && !isPrivate && !home;
    return { id:tab.id, index, isPrivate, pinned:!!tab.pinned, home, loading:!hidden && tab.loading, title,
      sleeping, audible:!hidden && !isPrivate && !!tab.audible, muted:!hidden && !isPrivate && !!tab.muted,
      site:sleeping?'休眠 · '+site:site, icon };
  });
}
type Item = ReturnType<typeof visibleTabs>[number];
const canMove = (tab: Item, target?: Item) => !!target && tab.id !== target.id && tab.pinned === target.pinned;

function useWorkspace({ state, invoke, onShowTab, onPrivate, icons }: Props) {
  const active = state.tabs.find(t => t.id === state.activeId);
  const privateMode = !!active?.isPrivate;
  const tabs = useMemo(() => visibleTabs(state.tabs, privateMode, icons), [state.tabs, privateMode, icons]);
  const full = tabs.length >= MAX_TABS;
  const canReopen = !!active && !privateMode && !!state.canReopen && !full;
  const focusAfterSort = useRef<HTMLButtonElement | null>(null);
  const [menu, setMenu] = useState<{ tab: Item; x: number; y: number } | null>(null);
  useEffect(() => {
    if (!menu) return;
    const close = () => setMenu(null);
    const key = (event: Event) => { if ((event as unknown as { key?: string }).key === 'Escape') setMenu(null); };
    window.addEventListener('pointerdown', close);
    window.addEventListener('keydown', key);
    window.addEventListener('blur', close);
    return () => {
      window.removeEventListener('pointerdown', close);
      window.removeEventListener('keydown', key);
      window.removeEventListener('blur', close);
    };
  }, [menu]);
  const order = tabs.map(t => `${t.id}:${t.pinned}`).join(',');
  useLayoutEffect(() => {
    // A keyed DOM move or a newly disabled end-of-group button can drop keyboard focus.
    const origin = focusAfterSort.current;
    focusAfterSort.current = null;
    if (!origin?.isConnected || (document.activeElement !== document.body && document.activeElement !== origin)) return;
    const button = origin.disabled ? origin.closest('[data-tab-id]')?.querySelector('button') : origin;
    button?.focus({ preventScroll: true });
    button?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [order]);

  async function show(action: string, payload: Record<string, unknown>) {
    if (await invoke(action, payload) !== undefined) onShowTab();
  }
  async function sort(action: string, payload: Record<string, unknown>, button?: HTMLButtonElement) {
    focusAfterSort.current = button ?? null;
    if (await invoke(action, payload) === undefined && focusAfterSort.current === button) focusAfterSort.current = null;
  }
  function move(tab: Item, target?: Item, button?: HTMLButtonElement) {
    if (target && canMove(tab, target)) void sort('moveTab', { id: tab.id, targetId: target.id }, button);
  }
  function keyMove(event: KeyboardEvent, tab: Item) {
    if (!event.altKey || event.ctrlKey || event.metaKey || event.shiftKey || !(event.target instanceof HTMLButtonElement)) return;
    if (event.key !== 'ArrowUp' && event.key !== 'ArrowDown') return;
    event.preventDefault();
    move(tab, tabs[tab.index + (event.key === 'ArrowUp' ? -1 : 1)], event.target);
  }
  return {
    tabs, privateMode, full, canReopen, move, keyMove, onPrivate, menu, setMenu,
    openMenu: (tab: Item, x: number, y: number) => setMenu({
      tab, x: Math.max(8, Math.min(x, window.innerWidth - 196)), y: Math.max(8, Math.min(y, window.innerHeight - 196)),
    }),
    closeMenu: () => setMenu(null),
    audio: (tab: Item, event: { stopPropagation(): void }) => {
      event.stopPropagation();
      void invoke('setTabMuted', { id: tab.id, muted: !tab.muted });
    },
    batch: (mode: 'others' | 'right' | 'sleeping', tab: Item) => {
      setMenu(null);
      void invoke('closeTabs', { mode, id: tab.id });
    },
    copyTabLink: (tab: Item) => {
      setMenu(null);
      void invoke('copyTabLink', { id: tab.id });
    },
    closeFromMenu: (tab: Item) => {
      setMenu(null);
      void invoke('closeTab', { id: tab.id });
    },
    windows: state.platform === 'windows', privateAvailable: state.privateAvailable,
    reopen: () => canReopen && show('reopenTab', { tabId: state.activeId }),
    create: () => show('newTab', { isPrivate: false }),
    select: (tab: Item) => show('switchTab', { id: tab.id }),
    close: (tab: Item) => invoke('closeTab', { id: tab.id }),
    pin: (tab: Item, button: HTMLButtonElement) => {
      if (!tab.isPrivate) void sort('setTabPinned', { id: tab.id, pinned: !tab.pinned }, button);
    },
  };
}
type Workspace = ReturnType<typeof useWorkspace>;
type Controls = { ui: Workspace; sidebar?: boolean };

function TabIcon({ tab }: { tab: Item }) {
  if (tab.isPrivate) return <VenetianMask size={18} aria-label="无痕" />;
  if (tab.sleeping) return <Moon size={16} aria-label="已休眠" />;
  if (tab.loading) return <LoaderCircle size={16} className="spin" />;
  if (tab.home) return <span className="mica-mark small" aria-hidden="true"><i /><i /><i /></span>;
  if (tab.icon) return <img alt="" src={tab.icon} draggable={false} width="18" height="18" />;
  return <Globe2 size={17} />;
}
function AudioButton({ ui, tab, sidebar }: Controls & { tab: Item }) {
  if (!tab.audible && !tab.muted) return null;
  const text = tab.muted ? '取消静音' : '静音';
  return <button type="button" className="tw-audio" data-testid={sidebar ? 'sidebar-audio-tab' : 'tab-audio'}
    aria-label={`${text} ${tab.title}`} aria-pressed={tab.muted} title={`${text}标签页`}
    onClick={event => ui.audio(tab, event)}>
    {tab.muted ? <VolumeX size={14} /> : <Volume2 size={14} />}
  </button>;
}
function TabMenu({ ui }: { ui: Workspace }) {
  const menu = ui.menu;
  if (!menu) return null;
  const tab = menu.tab;
  if (tab.isPrivate && !ui.privateMode) return null;
  return <div className="tw-menu" role="menu" data-testid="tab-menu" style={{ left: menu.x, top: menu.y }}
    onPointerDown={event => event.stopPropagation()}>
    {!tab.isPrivate && <>
      <button type="button" role="menuitem" data-testid="tab-menu-close-others" onClick={() => ui.batch('others', tab)}>关闭其他标签</button>
      <button type="button" role="menuitem" data-testid="tab-menu-close-right" onClick={() => ui.batch('right', tab)}>关闭右侧标签</button>
      <button type="button" role="menuitem" data-testid="tab-menu-close-sleeping" onClick={() => ui.batch('sleeping', tab)}>关闭已休眠标签</button>
      <button type="button" role="menuitem" data-testid="tab-menu-copy-link" onClick={() => ui.copyTabLink(tab)}>复制标签链接</button>
    </>}
    <button type="button" role="menuitem" data-testid="tab-menu-close" onClick={() => ui.closeFromMenu(tab)}>关闭标签</button>
  </div>;
}
function PinButton({ ui, tab, sidebar }: Controls & { tab: Item }) {
  const text = tab.pinned ? '取消固定' : '固定';
  return <button type="button" className="tw-pin" data-testid={sidebar ? 'sidebar-pin-tab' : 'tab-pin'}
    aria-label={`${text} ${tab.title}`} aria-pressed={tab.pinned} title={`${text}标签页`}
    onClick={e => ui.pin(tab, e.currentTarget)}>
    {tab.pinned && !sidebar ? <PinOff size={15} /> : <Pin size={sidebar ? 13 : 15} fill={tab.pinned ? 'currentColor' : 'none'} />}
    {!sidebar && text}
  </button>;
}
function ReopenButton({ ui, sidebar }: Controls) {
  if (ui.privateMode) return null;
  const text = '恢复最近关闭的普通标签页';
  return <button type="button" className={sidebar ? 'tw-reopen' : 'subtle'} disabled={!ui.canReopen}
    data-testid={sidebar ? 'sidebar-reopen-tab' : 'overview-reopen-tab'} aria-label={text}
    title={ui.full ? '已达 40 页上限' : !ui.canReopen ? '暂无可恢复的标签页' : text + (ui.windows ? ' (Ctrl+Shift+T)' : '')}
    onClick={() => void ui.reopen()}><Undo2 size={sidebar ? 14 : 16} />{sidebar ? '恢复' : '恢复关闭页'}</button>;
}
function NewTabs({ ui }: { ui: Workspace }) {
  return <>
    <button type="button" className="primary" data-testid="overview-new-tab"
      disabled={ui.full} onClick={() => void ui.create()}>
      <Plus size={17} /><span>{ui.privateMode ? '新建普通标签页' : '新标签页'}</span>
    </button>
    <button type="button" className="subtle tw-private" data-testid="overview-new-private"
      disabled={ui.full && ui.privateAvailable} onClick={ui.onPrivate}>
      <VenetianMask size={17} />{ui.privateAvailable ? '新建无痕页' : '无痕浏览设置'}
    </button>
  </>;
}

export function TabSidebar(props: SidebarProps) {
  const { state, panelOpen, onOverview } = props;
  const ui = useWorkspace(props);
  const { tabs } = ui;
  const list = useRef<HTMLDivElement>(null);
  const searchRef = useRef<HTMLInputElement>(null);
  const [query, setQuery] = useState('');
  const dragId = useRef('');
  const [drop, setDrop] = useState<{ id: string; edge: 'before' | 'after' }>();
  // The rail hides the search field. Keep its draft for expansion without hiding tabs.
  const needle = props.rail ? '' : query.trim().toLowerCase();
  const filtering = needle.length > 0;
  const visible = useMemo(() => filtering
    ? tabs.filter(tab => `${tab.title} ${tab.site}`.toLowerCase().includes(needle))
    : tabs, [tabs, filtering, needle]);
  const clearSearch = (refocus = true) => {
    setQuery('');
    if (refocus) searchRef.current?.focus();
  };
  const choose = (tab: Item) => { setQuery(''); void ui.select(tab); };
  function endDrag() { dragId.current = ''; setDrop(undefined); }
  useLayoutEffect(() => {
    endDrag();
    if (!panelOpen) list.current?.querySelector('[aria-selected="true"]')?.scrollIntoView({ block: 'nearest', inline: 'nearest' });
  }, [state.activeId, panelOpen, filtering]);
  function focusTab(event: KeyboardEvent, index: number) {
    if (event.altKey || event.ctrlKey || event.metaKey || event.shiftKey) return;
    const nodes = list.current?.querySelectorAll<HTMLButtonElement>('[role="tab"]');
    if (!nodes?.length) return;
    const next = event.key === 'ArrowUp' ? index - 1 : event.key === 'ArrowDown' ? index + 1 :
      event.key === 'Home' ? 0 : event.key === 'End' ? nodes.length - 1 : null;
    if (next === null) return;
    event.preventDefault();
    nodes[(next + nodes.length) % nodes.length]?.focus();
  }
  const newTitle = ui.privateMode ? '新建普通标签页' : '新建标签页';
  const privateTitle = ui.privateAvailable ? '新建无痕页' : '无痕浏览设置';
  return <>
    <div className="tw-side-top">
      <div className="tw-side-row">
        <button type="button" className="new-tab tw-new" data-testid="sidebar-new-tab"
          title={newTitle + (ui.windows ? ' (Ctrl+T)' : '')} onClick={() => void ui.create()}>
          <Plus size={16} /><span className="nav-label">新建</span>
        </button>
        <button type="button" className="tw-tool private-new" data-testid="new-private"
          aria-label={privateTitle} title={privateTitle + (ui.windows && ui.privateAvailable ? ' (Ctrl+Shift+N)' : '')}
          onClick={ui.onPrivate}><VenetianMask size={16} /></button>
        <button type="button" className="tw-tool" data-testid="open-tab-overview"
          aria-label="标签页概览" title="标签页概览" onClick={onOverview}><LayoutGrid size={16} /></button>
      </div>
      <div className="tw-search" role="search">
        <Search size={14} aria-hidden="true" />
        <input ref={searchRef} type="text" data-testid="tab-search" aria-label="搜索标签页"
          placeholder="搜索标签…" value={query} autoComplete="off" spellCheck={false} maxLength={120}
          onChange={event => setQuery(event.target.value)}
          onKeyDown={event => {
            if (event.key === 'Escape') {
              event.preventDefault(); event.stopPropagation();
              if (query) clearSearch(); else event.currentTarget.blur();
            } else if (event.key === 'ArrowDown' && visible.length) {
              event.preventDefault();
              list.current?.querySelector<HTMLButtonElement>('[role="tab"]')?.focus();
            } else if (event.key === 'Enter' && visible.length === 1) {
              event.preventDefault(); choose(visible[0]);
            }
          }} />
        {query && <button type="button" className="tw-search-clear" data-testid="tab-search-clear"
          aria-label="清除标签搜索" title="清除搜索" onClick={() => clearSearch()}>
          <X size={13} /></button>}
      </div>
    </div>
    <div className="section-label tw-header">
      <span className="tw-title">标签</span>
      <span className="tw-count" data-testid="tab-count">{filtering ? `${visible.length}/${tabs.length}` : tabs.length.toString().padStart(2, '0')}</span>
      <ReopenButton ui={ui} sidebar />
    </div>
    {filtering && visible.length === 0
      ? <div className="tw-empty" role="status" data-testid="tab-search-empty">
          <p>没有匹配{!ui.windows && `“${query.trim()}”`}的标签页</p>
          <button type="button" onClick={() => clearSearch()}>清除搜索</button>
        </div>
      : <div className="tab-list tw-list" role="tablist" aria-orientation="vertical" aria-label="浏览器标签页" ref={list}>
          {visible.map(tab => {
            const active = tab.id === state.activeId;
            const draggable = !filtering && state.platform !== 'android' && (canMove(tab, tabs[tab.index - 1]) || canMove(tab, tabs[tab.index + 1]));
            return <div key={tab.id} className={`tab-row${tab.isPrivate ? ' private-tab' : ''}${active && !panelOpen ? ' active' : ''}`}
              data-tab-id={tab.id} data-pinned={tab.pinned} data-drop={drop?.id === tab.id ? drop.edge : undefined}
              onContextMenu={event => { event.preventDefault(); ui.openMenu(tab, event.clientX, event.clientY); }}
              onKeyDown={e => { if (!filtering) ui.keyMove(e, tab); }} draggable={draggable}
              onDragStart={e => {
                if (!draggable) { e.preventDefault(); return; }
                dragId.current = tab.id;
                e.dataTransfer.effectAllowed = 'move';
                // Keep the browser's internal drag payload and drag image free of page details.
                e.dataTransfer.setData('application/x-mica-tab', 'move');
                const icon = e.currentTarget.querySelector('.tab-icon');
                if (icon) e.dataTransfer.setDragImage(icon, 10, 10);
              }}
              onDragOver={e => {
                const source = tabs.find(t => t.id === dragId.current);
                if (!source || !canMove(source, tab)) return;
                e.preventDefault();
                e.dataTransfer.dropEffect = 'move';
                if (drop?.id !== tab.id) setDrop({ id: tab.id, edge: source.index < tab.index ? 'after' : 'before' });
              }}
              onDragLeave={e => {
                if (!(e.relatedTarget instanceof Node && e.currentTarget.contains(e.relatedTarget))) setDrop(undefined);
              }}
              onDragEnd={endDrag}
              onDrop={e => {
                e.preventDefault();
                const source = tabs.find(t => t.id === dragId.current);
                endDrag();
                if (source) ui.move(source, tab);
              }}>
              <button type="button" role="tab" aria-selected={active} aria-keyshortcuts="Alt+ArrowUp Alt+ArrowDown"
                title={tab.title + (draggable ? ' · 拖动排序' : '')} onKeyDown={e => focusTab(e, tab.index)} onClick={() => choose(tab)}>
                <span className="tab-icon"><TabIcon tab={tab} /></span><span className="nav-label" dir="auto">{tab.title}</span>
              </button>
              {!tab.isPrivate && <AudioButton ui={ui} tab={tab} sidebar />}
              {!tab.isPrivate && <PinButton ui={ui} tab={tab} sidebar />}
              <button type="button" className="tab-close" title="关闭标签页" aria-label={`关闭 ${tab.title}`}
                onClick={() => void ui.close(tab)}><X size={14} /></button>
            </div>;
          })}
        </div>}
    <TabMenu ui={ui} />
  </>;
}

export function TabOverview(props: Props) {
  const ui = useWorkspace(props);
  const { tabs } = ui;
  const current = useRef<HTMLButtonElement>(null);
  const grid = useRef<HTMLDivElement>(null);
  const [organize, setOrganize] = useState(false);
  const [selected, setSelected] = useState<Set<string>>(() => new Set());
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const afterClose = useRef<number | null>(null);
  const pinned = tabs.filter(t => t.pinned).length;
  const privateCount = tabs.filter(t => t.isPrivate).length;
  const chosen = tabs.filter(t => selected.has(t.id));
  const allChosen = tabs.length > 0 && chosen.length === tabs.length;
  useEffect(() => {
    setSelected(prev => {
      const next = new Set([...prev].filter(id => tabs.some(t => t.id === id)));
      return next.size === prev.size ? prev : next;
    });
  }, [tabs]);
  useEffect(() => {
    if (busy || afterClose.current === null) return;
    const index = afterClose.current;
    afterClose.current = null;
    const cards = grid.current?.querySelectorAll<HTMLElement>('.tab-card');
    if (!cards?.length) return;
    cards[Math.min(index, cards.length - 1)]?.querySelector<HTMLButtonElement>('.tw-switch')?.focus({ preventScroll: true });
  }, [tabs, busy]);
  const toggle = (id: string) => setSelected(prev => {
    const next = new Set(prev);
    if (next.has(id)) next.delete(id); else next.add(id);
    return next;
  });
  const selectAll = () => setSelected(allChosen ? new Set() : new Set(tabs.map(t => t.id)));
  const leaveOrganize = () => { setOrganize(false); setSelected(new Set()); setMessage(''); };
  async function closeChosen() {
    if (!chosen.length || busy) return;
    const total = chosen.length;
    const note = chosen.some(t => t.isPrivate) ? '\n其中无痕标签页关闭后无法恢复。' : '';
    if (!window.confirm(`关闭所选的 ${total} 个标签页？${note}`)) return;
    const first = Math.min(...chosen.map(tab => tabs.findIndex(row => row.id === tab.id)).filter(i => i >= 0));
    setBusy(true);
    setMessage('');
    afterClose.current = Number.isFinite(first) ? first : null;
    let closed = 0;
    for (const tab of chosen) {
      try { await props.invoke('closeTab', { id: tab.id }); closed++; } catch { /* 计入未关闭 */ }
    }
    setSelected(new Set());
    setBusy(false);
    setMessage(closed === total ? `已关闭 ${closed} 个标签页` : `已关闭 ${closed} 个标签页，${total - closed} 个未关闭`);
  }
  return <section className="tab-overview" data-testid="tab-overview">
    <div className="tw-actions">
      <NewTabs ui={ui} />
      <ReopenButton ui={ui} />
      <Button variant={organize ? 'primary' : 'secondary'} className="tw-organize-toggle" data-testid="tab-organize-toggle"
        aria-pressed={organize} onClick={() => organize ? leaveOrganize() : setOrganize(true)}>
        {organize ? '完成整理' : '整理'}
      </Button>
    </div>
    {organize && <div className="tw-organize" data-testid="tab-organize-bar" role="group" aria-label="整理标签页">
      <span className="tw-organize-count" role="status" data-testid="tab-selected-count">已选 {chosen.length} 页</span>
      <Button variant="secondary" data-testid="tab-select-all" onClick={selectAll} disabled={busy}>
        {allChosen ? '取消全选' : '全选'}
      </Button>
      <Button variant="danger" data-testid="tab-close-selected" onClick={() => void closeChosen()}
        disabled={!chosen.length} loading={busy}>关闭所选</Button>
      {message && <span className="tw-organize-msg" role="status" data-testid="tab-organize-message">{message}</span>}
    </div>}
    <div className="tw-summary">
      <span role="status">共 {tabs.length} 页{pinned > 0 && ` · 已固定 ${pinned} 页`}{privateCount > 0 && ` · 无痕 ${privateCount} 页`}</span>
      {tabs.length > 1 && <button type="button" data-testid="tab-locate-current" onClick={() => current.current?.focus()}>
        <LocateFixed size={15} />定位当前页
      </button>}
    </div>
    {ui.full && <p className="tw-note">已达 {MAX_TABS} 页上限，请先关闭一个标签页。</p>}
    {privateCount > 0 && <p className="tw-note">{ui.privateMode ? '关闭无痕标签页后无法恢复。' : '切换到无痕页后才会显示其标题和网站。'}</p>}
    {organize && <p className="tw-note tw-organize-hint" data-testid="tab-organize-hint">整理模式：勾选多页后一起关闭，或用卡片下方的「置顶／前移／后移」调整顺序，不必拖动。</p>}
    <div className="tw-grid" ref={grid}>
      {tabs.map(tab => {
        const active = tab.id === props.state.activeId;
        const checked = selected.has(tab.id);
        return <article className={`tab-card${checked ? ' is-checked' : ''}`} key={tab.id} data-tab-id={tab.id} data-pinned={tab.pinned}
          data-private={tab.isPrivate} data-active={active} data-selected={checked} onKeyDown={e => ui.keyMove(e, tab)}
          onContextMenu={event => { event.preventDefault(); ui.openMenu(tab, event.clientX, event.clientY); }}>
          <div className="tw-top">
            {organize && <input type="checkbox" className="tw-check" checked={checked} aria-label={`选择 ${tab.title}`}
              data-testid="tab-select" onChange={() => toggle(tab.id)} />}
            <button type="button" ref={active ? current : undefined} className="tw-switch" data-testid="tab-switch"
              aria-current={active ? 'page' : undefined} aria-keyshortcuts="Alt+ArrowUp Alt+ArrowDown"
              title={tab.title} onClick={() => void ui.select(tab)}>
              <span className="tw-symbol"><TabIcon tab={tab} /></span>
              <span className="tw-name"><strong dir="auto">{tab.title}</strong><small dir="ltr">{tab.site}</small></span>
              {active && <span className="tw-current">当前</span>}
            </button>
            <AudioButton ui={ui} tab={tab} />
            <button type="button" className="icon-btn tw-more" title="更多操作" aria-label={`更多操作 ${tab.title}`}
              data-testid="tab-menu-button" onClick={event => {
                const box = event.currentTarget.getBoundingClientRect();
                ui.openMenu(tab, box.left, box.bottom + 4);
              }}><MoreHorizontal size={17} /></button>
            <button type="button" className="tw-close" title="关闭标签页" aria-label={`关闭 ${tab.title}`}
              data-testid="tab-close" onClick={() => void ui.close(tab)}><X size={17} /></button>
          </div>
          {organize && <>
            {!active && !ui.privateMode && !tab.isPrivate && !tab.home && !tab.sleeping && !tab.loading && !tab.pinned && props.state.platform!=='preview' &&
              <button className="tw-sleep" data-testid="tab-sleep" onClick={()=>{
                const row=props.state.tabs[tab.index];
                if (window.confirm('休眠这个后台页？下次切换时会重新加载，页面位置、未提交内容和页内导航记录可能丢失。'))
                  void props.invoke('sleepTab',{id:row.id,tabId:props.state.activeId,viewportRevision:props.state.viewportRevision,
                    documentRevision:row.documentRevision,expectedUrl:row.url});
              }}>休眠此页 · 释放内存</button>}
            <div className="tw-card-tools">
              {tab.isPrivate ? <span className="tw-private"><VenetianMask size={16} />无痕</span> : <PinButton ui={ui} tab={tab} />}
              <button type="button" data-testid="tab-move-prev" disabled={!canMove(tab, tabs[tab.index - 1])}
                aria-label={`前移 ${tab.title}`} title="前移 (Alt+↑)" onClick={e => ui.move(tab, tabs[tab.index - 1], e.currentTarget)}>
                <ArrowUp size={15} />前移
              </button>
              <button type="button" data-testid="tab-move-next" disabled={!canMove(tab, tabs[tab.index + 1])}
                aria-label={`后移 ${tab.title}`} title="后移 (Alt+↓)" onClick={e => ui.move(tab, tabs[tab.index + 1], e.currentTarget)}>
                <ArrowDown size={15} />后移
              </button>
            </div>
          </>}
        </article>;
      })}
    </div>
    <TabMenu ui={ui} />
  </section>;
}
