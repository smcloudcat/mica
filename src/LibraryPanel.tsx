import { Fragment, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import { ArrowDownToLine, ArrowUpFromLine, Check, ChevronDown, ChevronRight, Clock3, Clapperboard, Folder, FolderPlus, Globe2, MoreHorizontal, Pencil, Repeat2, Search, Star, Trash2, X } from 'lucide-react';
import { filterRecords, filterSearchQueries, historyGroup, label, localDayStart, nextDayRefreshDelay, PAGE_SIZE, previewImport, webAddress, type Order, type Range } from './library';
import { EmptyState } from './ui/State';
import { Notice } from './ui/Notice';
import { RefreshCw } from 'lucide-react';
import { useLibraryActions } from './library-actions';
import { ActionError } from './action-errors';
import type { Bookmark, Snapshot } from './types';

type WatchTab = { count: number; enabled: boolean; node: ReactNode };
type Props = {
  kind: 'history' | 'bookmarks';
  state: Snapshot;
  readOnly: boolean;
  navigate: (url: string) => void;
  invoke: (action: string, payload: Record<string, unknown>) => Promise<unknown>;
  historyTab?: HistoryTab;
  onHistoryTab?: (tab: HistoryTab) => void;
  watch?: WatchTab;
  canBookmarkCurrent?: boolean;
  onBookmarkCurrent?: () => void;
};
type Prompt = { revision: number } & (
  | { action: 'clearHistory' }
  | { action: 'removeHistory'; indices: number[] }
  | { action: 'clearSearchQueries' }
  | { action: 'removeSearchQueries'; indices: number[] }
  | { action: 'removeBookmark'; item: Bookmark }
  | { action: 'removeBookmarks'; urls: string[] }
  | { action: 'importBookmarks'; preview: ReturnType<typeof previewImport> }
);
type HistoryTab = 'visits' | 'queries' | 'watch';
const shortTime = new Intl.DateTimeFormat('zh-CN', {hour:'2-digit',minute:'2-digit',hour12:false});
const shortDate = new Intl.DateTimeFormat('zh-CN', {year:'numeric',month:'short',day:'numeric'});
const hostOf = (url: string) => webAddress(url)?.hostname.replace(/^www\./, '') ?? '';

export default function LibraryPanel({ kind, state, readOnly, navigate, invoke, historyTab, onHistoryTab, watch, canBookmarkCurrent, onBookmarkCurrent }: Props) {
  const history = kind === 'history';
  const revision = history ? state.historyRevision : state.bookmarkRevision;
  const rows = state[kind];
  const [query, setQuery] = useState('');
  const [folder, setFolder] = useState<string | null>(null);
  const [order, setOrder] = useState<Order>('recent');
  const [range, setRange] = useState<Range>('all');
  const [internalTab, setInternalTab] = useState<HistoryTab>('visits');
  const tab = historyTab ?? internalTab;
  const setTab = onHistoryTab ?? setInternalTab;
  const [limit, setLimit] = useState(PAGE_SIZE);
  const [localBusy, setBusy] = useState(false);
  const active = state.tabs.find(row => row.id === state.activeId);
  const mutations = useLibraryActions(`${kind}:${state.activeId}:${active?.documentRevision}:${active?.url}:${readOnly}`,
    revision, readOnly || state.platform === 'preview');
  const busy = localBusy || !!mutations.pending;
  const [message, setMessage] = useState('');
  const [edit, setEdit] = useState<(Bookmark & {revision:number}) | null>(null);
  const [moveFolder, setMoveFolder] = useState('');
  const [moveTarget, setMoveTarget] = useState<{url:string;revision:number} | null>(null);
  const [moveTo, setMoveTo] = useState('');
  const [prompt, setPrompt] = useState<Prompt | null>(null);
  const [menu, setMenu] = useState<string | null>(null);
  const [foldersOpen, setFoldersOpen] = useState(true);
  const [newFolderOpen, setNewFolderOpen] = useState(false);
  const [newFolderName, setNewFolderName] = useState('');
  const queryRevision = state.searchQueryRevision;
  const [selection, setSelection] = useState<{revision:number; indices:Set<number>}>({revision,indices:new Set()});
  const [querySelection, setQuerySelection] = useState<{revision:number; indices:Set<number>}>({revision:queryRevision,indices:new Set()});
  const selected = selection.revision === revision ? selection.indices : new Set<number>();
  const chosenQueries = querySelection.revision === queryRevision ? querySelection.indices : new Set<number>();
  const choice = (indices: number[]) => setSelection({revision, indices:new Set(indices)});
  const chooseQueries = (indices: number[]) => setQuerySelection({revision:queryRevision, indices:new Set(indices)});
  const folderCounts = useMemo(() => {
    const counts = new Map<string,number>();
    for (const row of state.bookmarks) { const name = row.folder ?? ''; counts.set(name,(counts.get(name) ?? 0) + 1); }
    return counts;
  }, [state.bookmarks]);
  const folders = useMemo(() => [...folderCounts.keys()].filter(Boolean).sort(), [folderCounts]);
  const activeFolder = folder && !folders.includes(folder) ? null : folder;
  // 跨午夜或退到后台隔天回前台时，资料数组引用可能完全不变，不能只靠 rows/range 记忆 now。
  // 本地日未变化时保持同一个 Date 引用，避免普通切窗或定时兜底唤醒触发不必要的重算。
  const [now, setNow] = useState(() => new Date());
  useEffect(() => {
    if (typeof window === 'undefined' || typeof document === 'undefined') return;
    let timer: ReturnType<typeof setTimeout> | undefined;
    const refreshIfDayChanged = () => {
      setNow(prev => (localDayStart(prev) === localDayStart(new Date()) ? prev : new Date()));
    };
    const schedule = () => {
      if (timer !== undefined) clearTimeout(timer);
      timer = setTimeout(() => { refreshIfDayChanged(); schedule(); }, nextDayRefreshDelay(new Date()));
    };
    const onResume = () => { refreshIfDayChanged(); schedule(); };
    const onVisible = () => { if (!document.hidden) onResume(); };
    schedule();
    window.addEventListener('focus', refreshIfDayChanged);
    window.addEventListener('pageshow', onResume);
    document.addEventListener('visibilitychange', onVisible);
    return () => {
      if (timer !== undefined) clearTimeout(timer);
      window.removeEventListener('focus', refreshIfDayChanged);
      window.removeEventListener('pageshow', onResume);
      document.removeEventListener('visibilitychange', onVisible);
    };
  }, []);
  const matches = useMemo(() => filterRecords(rows, query, activeFolder, order, range, now), [rows,query,activeFolder,order,range,now]);
  const queryMatches = useMemo(() => filterSearchQueries(state.searchQueries, query, order, range, now), [state.searchQueries,query,order,range,now]);
  const promptBox = useRef<HTMLDivElement>(null);
  const promptRevision = (p: Prompt) => p.action === 'clearSearchQueries' || p.action === 'removeSearchQueries'
    ? queryRevision : p.action === 'clearHistory' || p.action === 'removeHistory' ? revision : state.bookmarkRevision;
  const stale = !!prompt && prompt.revision !== promptRevision(prompt);
  useLayoutEffect(() => {
    if (prompt) promptBox.current?.scrollIntoView({block:'nearest'});
  }, [prompt]);
  // 「继续观看」是历史的第三分段：零条续播时不占分段位置，正在查看时保留到离开。
  const showWatch = history && !!watch && (watch.count > 0 || (tab === 'watch' && watch.enabled));
  const activeTab: HistoryTab = !history ? 'visits' : tab === 'queries' ? 'queries' : tab === 'watch' && showWatch ? 'watch' : 'visits';
  const queriesTab = history && activeTab === 'queries';
  const watchTab = history && activeTab === 'watch';
  const totalCount = queriesTab ? state.searchQueries.length : rows.length;
  const activeMatches = queriesTab ? queryMatches : matches;
  const activeSelected = queriesTab ? chosenQueries : selected;
  const filtered = !!query.trim() || activeFolder !== null || range !== 'all';
  const emptyLibrary = !totalCount;
  const shown = matches.slice(0,limit);
  const shownQueries = queryMatches.slice(0,limit);
  const pageSelected = queriesTab ? shownQueries.every(m => chosenQueries.has(m.index)) && !!shownQueries.length
    : shown.every(m => selected.has(m.index)) && !!shown.length;
  const allSelected = activeSelected.size > 0 && activeSelected.size === activeMatches.length;
  const quickSearch = history && !watchTab && query.trim().length > 0 && query.trim().length <= 256 &&
    !/^[a-z][a-z\d+.-]*:/i.test(query.trim()) &&
    !/^(localhost|\[[\da-f:]+\]|[^\s/]+\.[^\s/]+)(:\d+)?([/?#]|$)/i.test(query.trim());
  function resetFilter() {
    setLimit(PAGE_SIZE); choice([]); chooseQueries([]); setEdit(null); setMessage(''); setPrompt(null); setMenu(null); setMoveTarget(null); setNewFolderOpen(false);
  }
  function resetAll() {
    setQuery(''); setFolder(null); setRange('all'); setOrder('recent'); resetFilter();
  }
  async function moveSelected() {
    if (readOnly || busy || !selected.size || state.platform === 'preview') return;
    const urls = matches.filter(m => selected.has(m.index)).map(m => m.item.url);
    if (!urls.length) return;
    setMessage('');
    await mutations.run('move', 'moveBookmarks', {revision,tabId:state.activeId, urls, folder:label(moveFolder,40)}, rows.length, x => x, () => {
        setMessage(`已将 ${urls.length} 条收藏移动到${moveFolder.trim() ? `「${label(moveFolder,40)}」` : '未分类'}。`);
        choice([]); setMoveFolder('');
    });
  }
  async function moveOne(url: string) {
    if (readOnly || busy) return;
    setMessage('');
    await mutations.run('move', 'moveBookmarks', {revision:moveTarget?.revision,tabId:state.activeId, urls:[url], folder:label(moveTo,40)}, rows.length, x => x, () => {
        setMessage(`已移动到${moveTo.trim() ? `「${label(moveTo,40)}」` : '未分类'}。`);
        setMoveTarget(null); setMoveTo('');
    });
  }
  function createFolder() {
    const name = label(newFolderName, 40);
    if (!name) return;
    setMoveFolder(name); setNewFolderName(''); setNewFolderOpen(false); setMenu(null); setMessage('');
    setMessage(`新文件夹「${name}」已就绪：勾选收藏后用「移动」归入，或编辑收藏时填写此名称。`);
  }
  async function transfer(action: 'pickBookmarkFile' | 'exportBookmarks') {
    if (busy || readOnly) return;
    setMessage(''); setMenu(null);
    await mutations.run(action === 'pickBookmarkFile' ? 'import' : 'export', action, {revision,tabId:state.activeId}, rows.length,
      result => {
        if (action !== 'pickBookmarkFile') return result;
        try { return previewImport(result as string, rows); }
        catch (reason) { throw new ActionError(/超过|过大/.test(String(reason)) ? 'CAPACITY_EXCEEDED' : 'INVALID_INPUT', action); }
      }, result => {
      if (action === 'exportBookmarks') setMessage(`已导出 ${result} 条收藏。备份未加密，请妥善保管。`);
      else setPrompt({ action:'importBookmarks', revision, preview:result as ReturnType<typeof previewImport> });
    });
  }
  async function importChrome() {
    if (busy || readOnly) return;
    setMessage(''); setMenu(null);
    await mutations.run('import', 'importChromeBookmarks', {revision,tabId:state.activeId}, rows.length,
      result => result as {added:number;duplicate:number;invalid:number;source:string}, result => {
      setMessage(result.added ? `已从 ${result.source} 新增 ${result.added} 条收藏，跳过重复 ${result.duplicate} 条。`
        : `没有可新增的收藏（重复 ${result.duplicate} 条、无效 ${result.invalid} 条）。`);
    });
  }
  async function apply() {
    if (!prompt || stale || busy || readOnly) return;
    const payload: Record<string,unknown> = { tabId:state.activeId, revision:prompt.revision };
    if (prompt.action === 'removeHistory' || prompt.action === 'removeSearchQueries') payload.indices = prompt.indices;
    if (prompt.action === 'removeBookmark') payload.url = prompt.item.url;
    if (prompt.action === 'removeBookmarks') payload.urls = prompt.urls;
    if (prompt.action === 'importBookmarks') payload.records = prompt.preview.records;
    if (!history) {
      const currentPrompt = prompt;
      const count = currentPrompt.action === 'removeBookmarks' ? rows.length - currentPrompt.urls.length : rows.length;
      await mutations.run(currentPrompt.action === 'importBookmarks' ? 'import' : 'remove', currentPrompt.action, payload, count, x => x, () => {
        setPrompt(null); choice([]); setEdit(null);
        if (currentPrompt.action === 'importBookmarks') {
          setQuery(''); setFolder(null); setLimit(PAGE_SIZE);
          setMessage(`已新增 ${currentPrompt.preview.records.length} 条收藏，原有收藏未修改。`);
        } else setMessage(currentPrompt.action === 'removeBookmarks' ? `已移除 ${currentPrompt.urls.length} 条收藏。` : '已移除收藏。');
      });
      return;
    }
    setBusy(true);
    try {
      if (await invoke(prompt.action,payload) === undefined) return;
      setPrompt(null); choice([]); setEdit(null);
      if (prompt.action === 'importBookmarks') {
        setQuery(''); setFolder(null); setLimit(PAGE_SIZE);
        setMessage(`已新增 ${prompt.preview.records.length} 条收藏，原有收藏未修改。`);
      } else if (prompt.action === 'removeHistory') setMessage(`已删除 ${prompt.indices.length} 条历史记录。`);
      else if (prompt.action === 'removeSearchQueries') setMessage(`已删除 ${prompt.indices.length} 条搜索记录。`);
      else if (prompt.action === 'clearSearchQueries') setMessage('已清空本机搜索记录。');
      else if (prompt.action === 'removeBookmarks') setMessage(`已移除 ${prompt.urls.length} 条收藏。`);
      else setMessage(prompt.action === 'clearHistory' ? '已清空本机浏览历史。' : '已移除收藏。');
    } finally { setBusy(false); }
  }
  async function saveEdit() {
    if (!edit || busy || readOnly || !edit.title.trim()) return;
    const name = label(edit.folder ?? '',40);
    await mutations.run('edit', 'editBookmark', {tabId:state.activeId, revision:edit.revision, url:edit.url, title:label(edit.title,160), folder:name}, rows.length, x => x, () => {
      setEdit(null); setMessage(name ? `已保存到「${name}」。` : '已保存到未分类。');
      if (activeFolder !== null && name !== activeFolder) setFolder(null);
    });
  }
  function ask(next: Prompt) { setEdit(null); setMessage(''); setMenu(null); setMoveTarget(null); setPrompt(next); }
  const locked = busy || !!prompt;
  return <section className={history ? 'library library-history' : 'library'} data-testid={`library-${kind}`}>
    <datalist id="library-folders">{folders.map(name => <option key={name} value={name}/>)}</datalist>
    <datalist id="library-move-folders">{folders.map(name => <option key={name} value={name}/>)}</datalist>
    {history && <div className="library-history-bar">
      <div className="library-tabs" role="tablist" aria-label="历史记录分类">
        <button type="button" role="tab" aria-selected={activeTab === 'visits'} data-testid="history-tab-visits" disabled={locked}
          onClick={() => { setTab('visits'); resetFilter(); }}><Clock3 size={15}/>访问记录 <small>{rows.length}</small></button>
        <button type="button" role="tab" aria-selected={queriesTab} data-testid="history-tab-queries" disabled={locked}
          onClick={() => { setTab('queries'); resetFilter(); }}><Search size={15}/>搜索记录 <small>{state.searchQueries.length}</small></button>
        {showWatch && <button type="button" role="tab" aria-selected={watchTab} data-testid="history-tab-watch" disabled={locked}
          onClick={() => { setTab('watch'); resetFilter(); }}><Clapperboard size={15}/>继续观看 <small>{watch!.count}</small></button>}
      </div>
      {!readOnly && !watchTab && <div className="library-actions">
        {(queriesTab ? !!state.searchQueries.length : !!rows.length) && <button className="subtle" disabled={locked} data-testid="history-clear"
          aria-label={queriesTab ? '清空搜索记录' : '清空历史'}
          onClick={() => ask(queriesTab ? {action:'clearSearchQueries',revision:queryRevision} : {action:'clearHistory',revision})}>
          <Trash2 size={14}/>{queriesTab ? '清空搜索记录' : '清空历史'}
        </button>}
      </div>}
    </div>}
    {watchTab ? <div className="library-watch-tab" data-testid="history-watch-tab">{watch!.node}</div> : <>
    {(readOnly || !history) && <div className="library-intro">
      <p>{readOnly ? '无痕浏览 · 这里只读显示普通浏览资料。' : `收藏备份未加密，最多 2,000 条。${state.platform === 'windows' ? '可从本机 Chrome／Edge 只读导入。' : ''}`}</p>
      {!readOnly && !history && <div className="library-actions">
        <button data-testid="library-new-folder" className="subtle" disabled={locked} aria-expanded={newFolderOpen}
          onClick={() => { setNewFolderOpen(v => !v); setNewFolderName(''); }}><FolderPlus size={15}/>新建文件夹</button>
        {state.platform === 'windows' && <button data-testid="library-chrome" className="subtle" disabled={locked} onClick={() => void importChrome()}><Star size={15}/>从 Chrome／Edge 导入</button>}
        <button data-testid="library-pick" className="subtle" disabled={locked} onClick={() => void transfer('pickBookmarkFile')}><ArrowDownToLine size={15}/>导入书签</button>
        <button data-testid="library-export" className="subtle" disabled={locked || !rows.length} title="导出全部收藏，文件未加密" onClick={() => void transfer('exportBookmarks')}><ArrowUpFromLine size={15}/>导出全部</button>
      </div>}
    </div>}
    {newFolderOpen && !history && !readOnly && <form className="library-new-folder" data-testid="library-new-folder-form"
      onSubmit={e => { e.preventDefault(); createFolder(); }}>
      <label>新文件夹名称<input autoFocus maxLength={40} autoComplete="off" placeholder="例如：工作资料" aria-label="新文件夹名称" value={newFolderName} disabled={locked} onChange={e => setNewFolderName(e.target.value)} /></label>
      <button className="subtle" type="submit" disabled={locked || !newFolderName.trim()}>创建</button>
      <button className="subtle" type="button" disabled={locked} onClick={() => { setNewFolderOpen(false); setNewFolderName(''); }}>取消</button>
    </form>}
    <div className="library-filter">
      <label className="library-search"><Search size={17}/>
        <input type="search" data-testid="library-query" autoComplete="off" autoCorrect="off" spellCheck={false} disabled={locked}
          value={query} maxLength={256} placeholder={queriesTab ? '搜索历史搜索词' : history ? '搜索标题或网址' : '搜索标题、网址或文件夹'}
          aria-label={queriesTab ? '搜索历史搜索词' : history ? '搜索历史' : '搜索收藏'}
          onChange={e => { setQuery(e.target.value); resetFilter(); }} />
      </label>
      {!history && <select aria-label="收藏排序" value={order} disabled={locked} onChange={e => { setOrder(e.target.value as Order); resetFilter(); }}>
        <option value="recent">最新收藏</option><option value="oldest">最早收藏</option><option value="title">标题顺序</option>
      </select>}
      {history && <>
        <select aria-label="时间范围" data-testid="history-range" value={range} disabled={locked} onChange={e => { setRange(e.target.value as Range); resetFilter(); }}>
          <option value="all">全部时间</option><option value="today">今天</option><option value="week">近 7 天</option><option value="month">近 30 天</option>
        </select>
        <select aria-label="历史排序" data-testid="history-order" value={order} disabled={locked} onChange={e => { setOrder(e.target.value as Order); resetFilter(); }}>
          <option value="recent">最新访问</option><option value="oldest">最早访问</option><option value="title">标题顺序</option>
        </select>
      </>}
    </div>
    {!history && folders.length > 0 && <div className="folder-chips" role="group" aria-label="文件夹筛选">
      <button type="button" className={activeFolder === null ? 'active' : ''} aria-pressed={activeFolder === null} disabled={locked}
        onClick={() => { setFolder(null); resetFilter(); }}>全部</button>
      <button type="button" className={activeFolder === '' ? 'active' : ''} aria-pressed={activeFolder === ''} disabled={locked}
        onClick={() => { setFolder(''); resetFilter(); }}>未分类</button>
      {folders.map(name => <button type="button" key={name} className={activeFolder === name ? 'active' : ''} aria-pressed={activeFolder === name} disabled={locked}
        onClick={() => { setFolder(name); resetFilter(); }}><Folder size={13}/>{name}</button>)}
    </div>}
    {quickSearch && <div className="library-quick-search">
      <button type="button" className="subtle" data-testid="history-quick-search" disabled={locked}
        onClick={() => navigate(query.trim())}><Search size={15}/>直接搜索「{query.trim()}」</button>
    </div>}
    <div className={`library-summary${activeSelected.size ? ' is-selecting' : ''}`}>
      <span>{activeSelected.size ? `已选 ${activeSelected.size} / ${activeMatches.length}` : activeMatches.length === totalCount ? `共 ${totalCount} 条` : `${activeMatches.length} / ${totalCount} 条`}</span>
      {!readOnly && !!activeMatches.length && <div className="library-actions">
        <button className="subtle" data-testid={history ? 'history-select' : 'bookmark-select'} disabled={locked}
          onClick={() => queriesTab
            ? chooseQueries(pageSelected ? [] : shownQueries.map(m=>m.index))
            : choice(pageSelected ? [] : shown.map(m=>m.index))}>
          {allSelected ? '取消全选' : '全选本页'}
        </button>
        <button className="subtle" disabled={locked || !activeSelected.size} data-testid={history ? 'history-remove' : 'bookmark-remove'}
          onClick={() => ask(queriesTab
            ? {action:'removeSearchQueries',indices:[...activeSelected],revision:queryRevision}
            : history ? {action:'removeHistory',indices:[...selected],revision}
            : {action:'removeBookmarks',urls:matches.filter(m=>selected.has(m.index)).map(m=>m.item.url),revision})}>
          <Trash2 size={14}/>删除所选{activeSelected.size ? ` (${activeSelected.size})` : ''}
        </button>
        {!history && <span className="library-move">
          <input list="library-move-folders" maxLength={40} placeholder="移动到文件夹" aria-label="移动到文件夹" disabled={locked || !selected.size}
            value={moveFolder} onChange={e => setMoveFolder(e.target.value)}/>
          <button className="subtle" disabled={locked || !selected.size} onClick={() => void moveSelected()}>移动</button>
        </span>}
      </div>}
    </div>
    {prompt && <div className="library-prompt" role="alert" ref={promptBox}>
      {stale ? <p>列表已变化，未执行操作。请重新选择。</p> : prompt.action === 'importBookmarks' ? <>
        <p>新增 {prompt.preview.records.length} 条，跳过重复 {prompt.preview.duplicate} 条、无效 {prompt.preview.invalid} 条。不会替换已有收藏。</p>
        {prompt.preview.records.slice(0,3).map(row => <small key={row.url} dir="ltr">{row.title} · {row.url}</small>)}
      </> : <p>{prompt.action === 'clearHistory' ? `清空本机全部 ${rows.length} 条历史记录？包括未显示的记录。` : prompt.action === 'removeHistory' ? `删除所选的 ${prompt.indices.length} 条历史记录？` : prompt.action === 'clearSearchQueries' ? `清空本机全部 ${state.searchQueries.length} 条搜索记录？` : prompt.action === 'removeSearchQueries' ? `删除所选的 ${prompt.indices.length} 条搜索记录？` : prompt.action === 'removeBookmarks' ? `移除所选的 ${prompt.urls.length} 条收藏？` : `移除收藏「${prompt.item.title || prompt.item.url}」？`} 此操作无法撤销。</p>}
      <div className="library-actions">
        <button className="subtle" disabled={busy} onClick={() => setPrompt(null)}>取消</button>
        {!stale && (prompt.action !== 'importBookmarks' || !!prompt.preview.records.length) && <button data-testid="library-confirm"
          className={prompt.action === 'importBookmarks' ? 'primary' : 'primary destructive'} disabled={busy} onClick={() => void apply()}>
          {prompt.action === 'importBookmarks' ? '确认导入' : '确认删除'}
        </button>}
      </div>
    </div>}
    {mutations.pending && <p role="status" data-testid="library-pending">正在处理…</p>}
    {!history && Object.entries(mutations.failures).map(([scope, failure]) => <Notice key={scope} tone="error" className="library-action-error"
      title={{import:'收藏导入未完成',export:'收藏导出未完成',edit:'收藏保存未完成',move:'收藏移动未完成',remove:'收藏删除未完成'}[scope]}
      testId={`library-${scope}-error`} actions={<>
        {scope === 'import' && failure.error.code !== 'ROLLBACK_FAILED' && <button className="subtle" disabled={busy} data-testid="library-import-retry"
          onClick={() => { setPrompt(null); if (failure.action === 'importChromeBookmarks') void importChrome(); else void transfer('pickBookmarkFile'); }}><RefreshCw size={14}/>重新选择来源</button>}
        <button className="subtle" disabled={busy} aria-label="关闭错误提示" onClick={() => mutations.dismiss(scope as keyof typeof mutations.failures)}><X size={14}/></button>
      </>}>
      <p>{failure.error.code === 'BRIDGE_UNAVAILABLE' ? '结果尚待核对，请先检查收藏列表，不要直接重复提交。' : failure.error.message}</p>
      <small data-testid={`library-${scope}-error-code`}>编号：{failure.error.code}</small>
      {['edit','move','remove'].includes(scope) && <p>已保留尚有效的选择与草稿；核对后重新确认。</p>}
    </Notice>)}
    {message && <p role="status" className="library-message" data-testid="library-message">{message}</p>}
    {!prompt && history && ((selection.indices.size > 0 && selection.revision !== revision) || (querySelection.indices.size > 0 && querySelection.revision !== queryRevision)) && <p role="status" className="library-message">列表已更新，请重新勾选。</p>}
    {!activeMatches.length && <EmptyState
      className="library-empty"
      testId="library-empty"
      icon={queriesTab ? <Search size={30}/> : history ? <Clock3 size={30}/> : <Star size={30}/>}
      title={emptyLibrary ? (queriesTab ? '还没有搜索记录' : history ? '还没有浏览足迹' : '还没有收藏') : !query.trim() && filtered ? '筛选范围内没有记录' : '没有匹配的结果'}
      description={emptyLibrary ? (queriesTab ? '在地址栏或首页搜索后，可在这里快速找回并管理搜索词。' : history ? '普通标签页的访问记录会显示在这里。' : '在普通网页点击地址栏的星标即可收藏，或从其他浏览器导入书签。') : !query.trim() && filtered ? '当前时间范围或文件夹内暂无记录，可重置筛选查看全部。' : '换个关键词，或重置筛选。'}
      action={filtered ? <button disabled={locked} className="subtle" onClick={resetAll}>重置筛选</button> : undefined}
      secondaryAction={emptyLibrary && !history && !readOnly ? <div className="library-empty-actions">
        <button className="primary" disabled={locked} onClick={() => void transfer('pickBookmarkFile')}><ArrowDownToLine size={15}/>导入书签</button>
        <button className="subtle" data-testid="bookmark-current" disabled={locked || !canBookmarkCurrent}
          title={canBookmarkCurrent ? '把当前网页加入收藏' : '先打开一个普通网页'} onClick={() => onBookmarkCurrent?.()}><Star size={15}/>收藏当前页</button>
      </div> : undefined}
    />}
    {!history && !emptyLibrary && !!matches.length && <h3 className="library-list-title" data-testid="library-list-title">
      {activeFolder === null ? '全部收藏' : activeFolder === '' ? '未分类' : activeFolder}<small>{matches.length} 条</small>
    </h3>}
    {!history && !queriesTab && folders.length > 0 && activeFolder === null && !query.trim() && <section className="folder-groups" data-testid="folder-groups">
      <button type="button" className="folder-groups-toggle" aria-expanded={foldersOpen} data-testid="folder-groups-toggle" onClick={() => setFoldersOpen(v => !v)}>
        {foldersOpen ? <ChevronDown size={16}/> : <ChevronRight size={16}/>}<span>文件夹</span><small>{folders.length} 个</small>
      </button>
      {foldersOpen && <div className="folder-group-list">
        {folders.map(name => <button type="button" className="folder-group-row" key={name} data-testid="folder-group" onClick={() => { setFolder(name); resetFilter(); }}>
          <Folder size={16}/><span>{name}</span><small>{folderCounts.get(name) ?? 0} 条</small><ChevronRight size={15}/>
        </button>)}
        <button type="button" className="folder-group-row" data-testid="folder-group-uncategorized" onClick={() => { setFolder(''); resetFilter(); }}>
          <Folder size={16}/><span>未分类</span><small>{folderCounts.get('') ?? 0} 条</small><ChevronRight size={15}/>
        </button>
      </div>}
    </section>}
    {queriesTab ? <div className="collection-list" data-testid="search-query-list">
      {shownQueries.map(({item,index},i) => {
        const group = historyGroup(item.time,now);
        const validTime = item.time > 0 && item.time <= 8640000000000000;
        return <Fragment key={`${item.time}-${item.text}`}>
          {group && (i === 0 || group !== historyGroup(shownQueries[i-1].item.time,now)) && <h3 className="library-day">{group}</h3>}
          <div className={`collection-item${chosenQueries.has(index) ? ' checked' : ''}`}>
            <button disabled={locked} onClick={() => navigate(item.text)} title={`搜索「${item.text}」`}>
              <span className="collection-icon"><Search size={17}/></span>
              <span><strong dir="auto">{item.text}</strong><small>回车即可用当前搜索引擎重新搜索</small></span>
              {validTime && <time>{shortTime.format(item.time)}</time>}
            </button>
            {!readOnly && <label className="library-check"><input type="checkbox" aria-label={`选择搜索 ${item.text}`} disabled={locked} checked={chosenQueries.has(index)} onChange={event => {
              const next = new Set(chosenQueries); if (event.target.checked) next.add(index); else next.delete(index);
              chooseQueries([...next]); setMessage('');
            }}/></label>}
            {!readOnly && <button className="icon-btn" aria-label="删除此搜索记录" disabled={locked}
              onClick={() => ask({action:'removeSearchQueries',indices:[index],revision:queryRevision})}><X size={16}/></button>}
          </div>
        </Fragment>;
      })}
    </div> : <div className="collection-list">
      {shown.map(({item,index},i) => {
        const group = history && historyGroup(item.time,now);
        const editing = edit && edit.url === item.url;
        const moving = moveTarget?.url === item.url;
        const validTime = item.time > 0 && item.time <= 8640000000000000;
        const open = menu === item.url;
        return <Fragment key={item.url}>
          {group && (i === 0 || group !== historyGroup(shown[i-1].item.time,now)) && <h3 className="library-day">{group}</h3>}
          {editing ? <form className="library-edit" onSubmit={e => { e.preventDefault(); void saveEdit(); }}>
            <label>收藏标题<input autoFocus required maxLength={160} autoComplete="off" value={edit.title} disabled={busy} onChange={e => setEdit({...edit,title:e.target.value})}/></label>
            <label>文件夹<input list="library-folders" maxLength={40} placeholder="输入新名称，留空为未分类" autoComplete="off" value={edit.folder ?? ''} disabled={busy} onChange={e => setEdit({...edit,folder:e.target.value})}/></label>
            <small dir="ltr">{item.url}</small>
            {edit.revision !== revision && <p>收藏列表已更新，草稿仍保留。
              {state.bookmarks.some(row => row.url === edit.url) && <button type="button" className="subtle" disabled={busy}
                data-testid="bookmark-edit-recheck" onClick={() => setEdit({...edit,revision})}><RefreshCw size={14}/>重新核对</button>}</p>}
            <div className="library-actions"><button type="button" className="subtle" disabled={busy} onClick={() => setEdit(null)}>取消</button>
            <button className="primary" disabled={busy || edit.revision !== revision || !edit.title.trim()}><Check size={15}/>保存</button></div>
          </form> : moving ? <form className="library-edit library-move-form" data-testid="bookmark-move-form" onSubmit={e => { e.preventDefault(); void moveOne(item.url); }}>
            <label>移动到文件夹<input autoFocus list="library-folders" maxLength={40} placeholder="输入新名称，留空为未分类" autoComplete="off" value={moveTo} disabled={busy} onChange={e => setMoveTo(e.target.value)}/></label>
            <small dir="ltr">{item.title || item.url}</small>
            <div className="library-actions"><button type="button" className="subtle" disabled={busy} onClick={() => { setMoveTarget(null); setMoveTo(''); }}>取消</button>
            {moveTarget?.revision !== revision && <p>收藏列表已更新，目标文件夹仍保留。
              {state.bookmarks.some(row => row.url === item.url) && <button type="button" className="subtle" disabled={busy}
                onClick={() => setMoveTarget({url:item.url,revision})}><RefreshCw size={14}/>重新核对</button>}</p>}
            <button className="primary" disabled={busy || moveTarget?.revision !== revision}>移动</button></div>
          </form> : <div className={`collection-item${selected.has(index) ? ' checked' : ''}${open ? ' menu-open' : ''}`}>
            <button disabled={locked} onClick={() => navigate(item.url)} title={item.url}>
              <span className="collection-icon">{history ? <Globe2 size={18}/> : <Star size={17}/>}</span>
              <span><strong dir="auto">{item.title || item.url}</strong>
                <small dir="ltr">{history ? [hostOf(item.url), validTime ? shortTime.format(item.time) : ''].filter(Boolean).join(' · ') : item.url}</small>
                {!history && item.folder && <em><Folder size={12}/> {item.folder}</em>}
                {history && (item.visits ?? 1) > 1 && <em><Repeat2 size={12}/> 访问 {item.visits} 次</em>}
              </span>
              {!history && validTime && <time>{shortDate.format(item.time)}</time>}
            </button>
            {!readOnly && <label className="library-check"><input type="checkbox" aria-label={`选择 ${item.title || item.url}`} disabled={locked} checked={selected.has(index)} onChange={event => {
              const next = new Set(selected); if (event.target.checked) next.add(index); else next.delete(index);
              setSelection({revision, indices:next}); setMessage('');
            }}/></label>}
            {!readOnly && <button type="button" className="collection-more" data-testid={history ? 'history-menu' : 'bookmark-menu'}
              aria-label="更多操作" aria-haspopup="menu" aria-expanded={open} disabled={locked}
              onClick={() => setMenu(open ? null : item.url)}><MoreHorizontal size={17}/></button>}
            {!readOnly && open && <div className="row-menu" role="menu" aria-label={history ? '记录操作' : '收藏操作'}>
              <button type="button" role="menuitem" data-testid={history ? 'history-row-open' : 'bookmark-row-open'}
                onClick={() => { setMenu(null); navigate(item.url); }}><Globe2 size={15}/>打开</button>
              {!history && <button type="button" role="menuitem" data-testid="bookmark-row-edit" aria-label="编辑收藏"
                onClick={() => { setMenu(null); setMessage(''); setEdit({...item,revision}); }}><Pencil size={15}/>编辑收藏</button>}
              {!history && <button type="button" role="menuitem" data-testid="bookmark-row-move"
                onClick={() => { setMenu(null); setMoveTarget({url:item.url,revision}); setMoveTo(item.folder ?? ''); setMessage(''); }}><Folder size={15}/>移动到…</button>}
              <button type="button" role="menuitem" className="danger" data-testid={history ? 'history-row-remove' : 'bookmark-row-remove'}
                onClick={() => ask(history ? { action:'removeHistory', indices:[index], revision } : {action:'removeBookmark', item, revision})}><Trash2 size={15}/>{history ? '删除此记录' : '移除收藏'}</button>
            </div>}
          </div>}
        </Fragment>;
      })}
    </div>}
    {activeMatches.length > limit && <button className="subtle library-more" disabled={locked} onClick={() => setLimit(n => n+PAGE_SIZE)}>继续显示（余 {activeMatches.length-limit} 条）</button>}
    </>}
  </section>;
}
