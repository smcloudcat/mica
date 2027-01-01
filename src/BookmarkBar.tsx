import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { ArrowLeft, ChevronLeft, ChevronRight, ChevronsRight, ExternalLink, Folder, Globe2, ListFilter, PanelTopClose, Star } from 'lucide-react';
import type { Snapshot } from './types';
import { bookmarkBarEntries, bookmarkMenuPage, fitBookmarkBar, type BookmarkBarEntry } from './bookmark-bar';
import './bookmark-bar.css';

type Row = BookmarkBarEntry & { command?: 'manage' | 'hide' | 'new' };
type MenuState = { rows: Row[]; page: number; parents: Row[][]; x: number; y: number; trigger: HTMLElement | null };
type Props = {
  state: Snapshot;
  icons: Record<string, string>;
  dismissKey: string;
  open: boolean;
  onOpenChange: (open: boolean) => void;
  navigate: (url: string) => void;
  openNew: (url: string) => void;
  manage: () => void;
  hide: () => void;
  nativePopup?: (items: Array<{ id: string; label: string }>, x: number, y: number) => Promise<unknown>;
  onError: () => void;
};

function SiteIcon({ url, icons }: { url?: string; icons: Props['icons'] }) {
  const source = url && icons[new URL(url).origin];
  const [failed, setFailed] = useState('');
  const cached = source && source !== failed && source.length <= 12000 && /^data:image\/png;base64,iVBORw0KGgo[A-Za-z0-9+/]+={0,2}$/.test(source);
  return <span className="bookmark-site-icon" aria-hidden="true">
    {cached ? <img src={source} alt="" draggable={false} onError={() => setFailed(source)} /> : <Globe2 size={15} />}
  </span>;
}

export default function BookmarkBar(props: Props) {
  const { state, icons, open, onOpenChange, navigate, openNew, manage, hide, nativePopup, onError, dismissKey } = props;
  const entries = useMemo(() => bookmarkBarEntries(state.bookmarks), [state.bookmarks]);
  const root = useRef<HTMLElement>(null), track = useRef<HTMLDivElement>(null), measure = useRef<HTMLDivElement>(null);
  const overflowMeasure = useRef<HTMLButtonElement>(null), popup = useRef<HTMLDivElement>(null);
  const [count, setCount] = useState(0), [nativeOpen, setNativeOpen] = useState('');
  const [menu, setMenu] = useState<MenuState | null>(null);
  const busy = useRef(false), scope = useRef(dismissKey), alive = useRef(true);
  useLayoutEffect(() => { scope.current = dismissKey; setMenu(null); onOpenChange(false); }, [dismissKey, onOpenChange]);
  useEffect(() => { alive.current = true; return () => { alive.current = false; }; }, []);
  useLayoutEffect(() => {
    const node = track.current, measurements = measure.current;
    if (!node || !measurements) return;
    let current = true;
    const fit = () => {
      const widths = Array.from(measurements.children, child => child.getBoundingClientRect().width);
      const gap = Number.parseFloat(getComputedStyle(node).columnGap) || 0;
      setCount(fitBookmarkBar(widths, node.clientWidth, gap, overflowMeasure.current?.getBoundingClientRect().width ?? 32));
    };
    const observer = new ResizeObserver(fit);
    observer.observe(node); observer.observe(measurements); fit();
    window.addEventListener('resize', fit);
    document.fonts?.ready.then(() => { if (current) fit(); });
    return () => { current = false; observer.disconnect(); window.removeEventListener('resize', fit); };
  }, [entries]);
  const close = (restore = false) => {
    const trigger = menu?.trigger;
    setMenu(null); onOpenChange(false);
    if (restore) trigger?.focus({ preventScroll: true });
  };
  useEffect(() => {
    if (!open || !menu) return;
    const dismiss = (event: PointerEvent) => { if (!root.current?.contains(event.target as Node)) close(); };
    const resize = () => close();
    window.addEventListener('pointerdown', dismiss, true); window.addEventListener('resize', resize);
    return () => { window.removeEventListener('pointerdown', dismiss, true); window.removeEventListener('resize', resize); };
  });
  useLayoutEffect(() => { if (open && menu) popup.current?.querySelector<HTMLElement>('[role="menuitem"]')?.focus({ preventScroll: true }); }, [open, menu]);

  function pageRows(value: MenuState): Row[] {
    const page = bookmarkMenuPage(value.rows, value.page);
    return [
      ...(value.parents.length ? [{ id: 'back', label: '返回文件夹' }] : []),
      ...page.rows,
      ...(page.previous ? [{ id: 'previous', label: '上一页' }] : []),
      ...(page.next ? [{ id: 'next', label: '下一页' }] : []),
      { id: 'manage', label: '管理收藏', command: 'manage' as const },
      { id: 'hide', label: '隐藏收藏栏', command: 'hide' as const },
    ];
  }
  function selected(value: MenuState, id: unknown): MenuState | null {
    if (id === 'previous' || id === 'next') return { ...value, page: value.page + (id === 'next' ? 1 : -1) };
    if (id === 'back') return { ...value, rows: value.parents[value.parents.length - 1], parents: value.parents.slice(0, -1), page: 0 };
    const row = pageRows(value).find(item => item.id === id);
    if (!row) return null;
    if (row.children) return { ...value, rows: row.children, parents: [...value.parents, value.rows], page: 0 };
    if (row.command === 'manage') manage();
    else if (row.command === 'hide') hide();
    else if (row.url) { if (row.command === 'new') openNew(row.url); else navigate(row.url); }
    return null;
  }
  async function show(rows: Row[], trigger: HTMLElement, x?: number, y?: number) {
    const rect = trigger.getBoundingClientRect();
    let value: MenuState | null = { rows, page: 0, parents: [], trigger, x: x ?? rect.left, y: y ?? rect.bottom };
    if (!nativePopup) { setMenu(value); onOpenChange(true); return; }
    if (busy.current) return;
    const started = scope.current;
    busy.current = true; setNativeOpen(trigger.dataset.entryId ?? 'overflow');
    try {
      while (value && alive.current && scope.current === started) {
        const choice = await nativePopup(pageRows(value).map(row => ({ id: row.id, label: `${row.children ? '▸ ' : ''}${row.label}` })), value.x, value.y);
        if (!alive.current || scope.current !== started || choice == null) break;
        value = selected(value, choice);
      }
      if (alive.current && scope.current === started) trigger.focus({ preventScroll: true });
    } catch { if (alive.current && scope.current === started) onError(); }
    finally { busy.current = false; if (alive.current) setNativeOpen(''); }
  }
  const activate = (entry: BookmarkBarEntry, trigger: HTMLElement, newTab = false) => {
    if (entry.children) void show(entry.children, trigger);
    else if (entry.url) { if (newTab) openNew(entry.url); else navigate(entry.url); }
  };
  const context = (entry: BookmarkBarEntry, trigger: HTMLElement, x: number, y: number) => {
    void show(entry.url ? [{ id: 'current', label: '打开', url: entry.url }, { id: 'new', label: '在新标签页打开', url: entry.url, command: 'new' }] : entry.children ?? [], trigger, x, y);
  };
  const icon = (entry: BookmarkBarEntry) => entry.children ? <Folder size={16} aria-hidden="true" /> : <SiteIcon url={entry.url} icons={icons} />;
  return <nav ref={root} className="bookmark-bar" aria-label="收藏栏" data-testid="bookmark-bar"
    onContextMenu={event => { if (!(event.target as HTMLElement).closest('button')) { event.preventDefault(); void show([], root.current!, event.clientX, event.clientY); } }}>
    <div className="bookmark-bar-track" ref={track} role="toolbar" aria-label="收藏网站"
      onKeyDown={event => {
        if (!['ArrowLeft', 'ArrowRight', 'Home', 'End'].includes(event.key)) return;
        const buttons = Array.from(track.current?.querySelectorAll<HTMLButtonElement>('button') ?? []);
        const index = buttons.indexOf(event.target as HTMLButtonElement);
        if (index < 0) return;
        event.preventDefault();
        const next = event.key === 'Home' ? 0 : event.key === 'End' ? buttons.length - 1 : (index + (event.key === 'ArrowRight' ? 1 : -1) + buttons.length) % buttons.length;
        buttons[next]?.focus({ preventScroll: true });
      }}>
      {!entries.length && <button type="button" className="bookmark-bar-item" data-testid="bookmark-bar-empty" onClick={manage}><Star size={16} /><span>我的收藏</span></button>}
      {entries.slice(0, count).map(entry => <button type="button" className="bookmark-bar-item" key={entry.id}
        data-testid="bookmark-bar-item" data-entry-id={entry.id} title={entry.url ? `${entry.label}\n${entry.url}` : entry.label}
        aria-haspopup={entry.children ? 'menu' : undefined} aria-expanded={entry.children ? nativeOpen === entry.id || (open && menu?.trigger?.dataset.entryId === entry.id) : undefined}
        onClick={event => activate(entry, event.currentTarget, event.ctrlKey || event.metaKey || event.shiftKey)}
        onAuxClick={event => { if (event.button === 1 && entry.url) { event.preventDefault(); openNew(entry.url); } }}
        onKeyDown={event => { if (event.key === 'ArrowDown' && entry.children) { event.preventDefault(); void show(entry.children, event.currentTarget); } }}
        onContextMenu={event => { event.preventDefault(); event.stopPropagation(); context(entry, event.currentTarget, event.clientX, event.clientY); }}>
        {icon(entry)}<span>{entry.label}</span>
      </button>)}
      {count < entries.length && <button type="button" className="bookmark-bar-overflow" data-testid="bookmark-bar-overflow"
        title="更多收藏" aria-label={`更多收藏（${entries.length - count} 项）`} aria-haspopup="menu" aria-expanded={nativeOpen === 'overflow' || open}
        onClick={event => void show(entries.slice(count), event.currentTarget)}><ChevronsRight size={17} /></button>}
    </div>
    <button type="button" className="bookmark-bar-manage" data-testid="bookmark-bar-manage" title="管理收藏" aria-label="管理收藏" onClick={manage}><ListFilter size={17} /></button>
    <div className="bookmark-measure-clip" aria-hidden="true" inert>
      <div className="bookmark-bar-measure" ref={measure}>
        {entries.map(entry => <button type="button" className="bookmark-bar-item" key={entry.id} tabIndex={-1}>{icon(entry)}<span>{entry.label}</span></button>)}
      </div>
    </div>
    <button type="button" className="bookmark-bar-overflow bookmark-overflow-measure" ref={overflowMeasure} tabIndex={-1} aria-hidden="true" inert><ChevronsRight size={17} /></button>
    {open && menu && <div ref={popup} className="bookmark-bar-menu" role="menu" aria-label="收藏菜单" data-testid="bookmark-bar-menu"
      style={{ left: Math.max(4, Math.min(menu.x - (root.current?.getBoundingClientRect().left ?? 0), (root.current?.clientWidth ?? 320) - 292)) }}
      onKeyDown={event => {
        if (event.key === 'Escape' || event.key === 'Tab') { if (event.key === 'Escape') { event.preventDefault(); event.stopPropagation(); } close(event.key === 'Escape'); return; }
        const nodes = Array.from(popup.current?.querySelectorAll<HTMLButtonElement>('[role="menuitem"]') ?? []);
        const index = nodes.indexOf(event.target as HTMLButtonElement);
        if (['ArrowUp', 'ArrowDown', 'Home', 'End'].includes(event.key)) {
          event.preventDefault();
          const next = event.key === 'Home' ? 0 : event.key === 'End' ? nodes.length - 1 : (index + (event.key === 'ArrowDown' ? 1 : -1) + nodes.length) % nodes.length;
          nodes[next]?.focus({ preventScroll: true });
        }
      }}>
      {pageRows(menu).map(row => <button type="button" role="menuitem" tabIndex={-1} key={row.id} data-menu-id={row.id}
        onClick={() => { const next = selected(menu, row.id); setMenu(next); if (!next) onOpenChange(false); }}>
        {row.id === 'back' ? <ArrowLeft size={16} /> : row.id === 'previous' ? <ChevronLeft size={16} /> : row.id === 'next' ? <ChevronRight size={16} /> :
          row.command === 'manage' ? <ListFilter size={16} /> : row.command === 'hide' ? <PanelTopClose size={16} /> : row.command === 'new' ? <ExternalLink size={16} /> : icon(row)}
        <span>{row.label}</span>{row.children && <ChevronRight size={14} />}
      </button>)}
    </div>}
  </nav>;
}
