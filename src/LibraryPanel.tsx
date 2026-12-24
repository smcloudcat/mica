import { Fragment, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { ArrowDownToLine, ArrowUpFromLine, Check, Clock3, Folder, Globe2, Pencil, Search, Star, Trash2, X } from 'lucide-react';
import { dayLabel, filterRecords, label, PAGE_SIZE, previewImport, type Order } from './library';
import type { Bookmark, Snapshot } from './types';

type Props = {
  kind: 'history' | 'bookmarks';
  state: Snapshot;
  readOnly: boolean;
  navigate: (url: string) => void;
  invoke: (action: string, payload: Record<string, unknown>) => Promise<unknown>;
};
type Prompt = { revision: number } & (
  | { action: 'clearHistory' }
  | { action: 'removeHistory'; indices: number[] }
  | { action: 'removeBookmark'; item: Bookmark }
  | { action: 'removeBookmarks'; urls: string[] }
  | { action: 'importBookmarks'; preview: ReturnType<typeof previewImport> }
);
const shortTime = new Intl.DateTimeFormat('zh-CN', {hour:'2-digit',minute:'2-digit',hour12:false});
const shortDate = new Intl.DateTimeFormat('zh-CN', {year:'numeric',month:'short',day:'numeric'});

export default function LibraryPanel({ kind, state, readOnly, navigate, invoke }: Props) {
  const history = kind === 'history';
  const revision = history ? state.historyRevision : state.bookmarkRevision;
  const rows = state[kind];
  const [query, setQuery] = useState('');
  const [folder, setFolder] = useState<string | null>(null);
  const [order, setOrder] = useState<Order>('recent');
  const [limit, setLimit] = useState(PAGE_SIZE);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [edit, setEdit] = useState<(Bookmark & {revision:number}) | null>(null);
  const [moveFolder, setMoveFolder] = useState('');
  const [prompt, setPrompt] = useState<Prompt | null>(null);
  const [selection, setSelection] = useState<{revision:number; indices:Set<number>}>({revision,indices:new Set()});
  const selected = selection.revision === revision ? selection.indices : new Set<number>();
  const choice = (indices: number[]) => setSelection({revision, indices:new Set(indices)});
  const folders = useMemo(() => [...new Set(state.bookmarks.map(b => b.folder ?? '').filter(Boolean))].sort(), [state.bookmarks]);
  const activeFolder = folder && !folders.includes(folder) ? null : folder;
  const matches = useMemo(() => filterRecords(rows, query, activeFolder, order), [rows,query,activeFolder,order]);
  const promptBox = useRef<HTMLDivElement>(null);
  const stale = !!prompt && prompt.revision !== revision;
  useLayoutEffect(() => {
    if (prompt) promptBox.current?.scrollIntoView({block:'nearest'});
  }, [prompt]);
  function resetFilter() {
    setLimit(PAGE_SIZE); choice([]); setEdit(null); setMessage(''); setPrompt(null);
  }
  async function moveSelected() {
    if (readOnly || busy || !selected.size || state.platform === 'preview') return;
    const urls = matches.filter(m => selected.has(m.index)).map(m => m.item.url);
    if (!urls.length) return;
    setBusy(true); setMessage('');
    try {
      const result = await invoke('moveBookmarks', {revision,tabId:state.activeId, urls, folder:label(moveFolder,40)});
      if (result !== undefined) {
        setMessage(`已将 ${urls.length} 条收藏移动到${moveFolder.trim() ? `「${label(moveFolder,40)}」` : '未分类'}。`);
        choice([]); setMoveFolder('');
      }
    } catch (error) { setMessage(error instanceof Error ? error.message : '移动失败'); }
    finally { setBusy(false); }
  }
  async function transfer(action: 'pickBookmarkFile' | 'exportBookmarks') {
    setMessage(''); setBusy(true); setEdit(null);
    try {
      const result = await invoke(action,{revision,tabId:state.activeId});
      if (result == null) return;
      if (action === 'exportBookmarks') setMessage(`已导出 ${result} 条收藏。备份未加密，请妥善保管。`);
      else setPrompt({ action:'importBookmarks', revision, preview:previewImport(String(result), rows) });
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '文件无法读取');
    } finally { setBusy(false); }
  }
  async function importChrome() {
    setMessage(''); setBusy(true); setEdit(null); setPrompt(null);
    try {
      const result = await invoke('importChromeBookmarks', {revision,tabId:state.activeId}) as {added:number;duplicate:number;invalid:number;source:string} | null | undefined;
      if (result == null) return;
      setMessage(result.added ? `已从 ${result.source} 新增 ${result.added} 条收藏，跳过重复 ${result.duplicate} 条。`
        : `没有可新增的收藏（重复 ${result.duplicate} 条、无效 ${result.invalid} 条）。`);
    } catch (error) {
      setMessage(error instanceof Error ? error.message : '无法读取 Chrome／Edge 书签');
    } finally { setBusy(false); }
  }
  async function apply() {
    if (!prompt || stale || busy || readOnly) return;
    const payload: Record<string,unknown> = { tabId:state.activeId, revision:prompt.revision };
    if (prompt.action === 'removeHistory') payload.indices = prompt.indices;
    if (prompt.action === 'removeBookmark') payload.url = prompt.item.url;
    if (prompt.action === 'removeBookmarks') payload.urls = prompt.urls;
    if (prompt.action === 'importBookmarks') payload.records = prompt.preview.records;
    setBusy(true);
    try {
      if (await invoke(prompt.action,payload) === undefined) return;
      setPrompt(null); choice([]); setEdit(null);
      if (prompt.action === 'importBookmarks') {
        setQuery(''); setFolder(null); setLimit(PAGE_SIZE);
        setMessage(`已新增 ${prompt.preview.records.length} 条收藏，原有收藏未修改。`);
      } else if (prompt.action === 'removeHistory') setMessage(`已删除 ${prompt.indices.length} 条历史记录。`);
      else if (prompt.action === 'removeBookmarks') setMessage(`已移除 ${prompt.urls.length} 条收藏。`);
      else setMessage(prompt.action === 'clearHistory' ? '已清空本机浏览历史。' : '已移除收藏。');
    } finally { setBusy(false); }
  }
  async function saveEdit() {
    if (!edit || busy || readOnly || !edit.title.trim()) return;
    const name = label(edit.folder ?? '',40);
    setBusy(true);
    try {
      const result = await invoke('editBookmark', {tabId:state.activeId, revision:edit.revision, url:edit.url, title:label(edit.title,160), folder:name});
      if (result === undefined) return;
      setEdit(null); setMessage(name ? `已保存到「${name}」。` : '已保存到未分类。');
      if (activeFolder !== null && name !== activeFolder) setFolder(null);
    } finally { setBusy(false); }
  }
  function ask(next: Prompt) { setEdit(null); setMessage(''); setPrompt(next); }
  const locked = busy || !!prompt;
  const shown = matches.slice(0,limit);
  const now = new Date();
  return <section className="library" data-testid={`library-${kind}`}>
    <div className="library-intro">
      <p>{readOnly ? '无痕浏览 · 这里只读显示普通浏览资料。' : history ? '保留各网址最近一次访问，仅存于本机。' : '编辑时可新建文件夹。可一键从本机 Chrome／Edge 导入，或导入 Mica 收藏 JSON、书签 HTML；只读原浏览器文件，备份未加密，最多 2 MiB。'}</p>
      {!readOnly && !history && <div className="library-actions">
        {state.platform === 'windows' && <button data-testid="library-chrome" className="subtle" disabled={locked} onClick={() => void importChrome()}><Star size={15}/>从 Chrome／Edge 导入</button>}
        <button data-testid="library-pick" className="subtle" disabled={locked} onClick={() => void transfer('pickBookmarkFile')}><ArrowDownToLine size={15}/>导入 JSON / 书签</button>
        <button data-testid="library-export" className="subtle" disabled={locked || !rows.length} title="导出全部收藏，文件未加密" onClick={() => void transfer('exportBookmarks')}><ArrowUpFromLine size={15}/>导出全部</button>
      </div>}
      {!readOnly && history && !!rows.length && <button className="subtle" disabled={locked} data-testid="history-clear" onClick={() => ask({action:'clearHistory',revision})}><Trash2 size={14}/>清空历史</button>}
    </div>
    <div className="library-filter">
      <label className="library-search"><Search size={17}/>
        <input type="search" data-testid="library-query" autoComplete="off" autoCorrect="off" spellCheck={false} disabled={locked}
          value={query} maxLength={256} placeholder={history ? '搜索标题或网址' : '搜索标题、网址或文件夹'} aria-label={history ? '搜索历史' : '搜索收藏'}
          onChange={e => { setQuery(e.target.value); resetFilter(); }} />
      </label>
      {!history && <>
        <select aria-label="筛选文件夹" disabled={locked} value={activeFolder === null ? '*' : ':' + activeFolder}
          onChange={e => { setFolder(e.target.value === '*' ? null : e.target.value.slice(1)); resetFilter(); }}>
          <option value="*">全部文件夹</option><option value=":">未分类</option>
          {folders.map(name => <option key={name} value={':'+name}>{name}</option>)}
        </select>
        <select aria-label="收藏排序" value={order} disabled={locked} onChange={e => { setOrder(e.target.value as Order); resetFilter(); }}>
          <option value="recent">最新收藏</option><option value="oldest">最早收藏</option><option value="title">标题顺序</option>
        </select>
      </>}
    </div>
    <div className="library-summary">
      <span>{matches.length === rows.length ? `共 ${rows.length} 条` : `${matches.length} / ${rows.length} 条`}</span>
      {!readOnly && !!matches.length && <div className="library-actions">
        <button className="subtle" data-testid={history ? 'history-select' : 'bookmark-select'} disabled={locked}
          onClick={() => choice(selected.size === matches.length ? [] : matches.map(m=>m.index))}>
          {selected.size === matches.length ? '取消全选' : '全选结果'}
        </button>
        <button className="subtle" disabled={locked || !selected.size} data-testid={history ? 'history-remove' : 'bookmark-remove'}
          onClick={() => ask(history ? {action:'removeHistory',indices:[...selected],revision}
            : {action:'removeBookmarks',urls:matches.filter(m=>selected.has(m.index)).map(m=>m.item.url),revision})}>
          <Trash2 size={14}/>删除所选{selected.size ? ` (${selected.size})` : ''}
        </button>
        {!history && state.platform === 'windows' && <span className="library-move">
          <input list="library-move-folders" maxLength={40} placeholder="移动到文件夹" aria-label="移动到文件夹" disabled={locked || !selected.size}
            value={moveFolder} onChange={e => setMoveFolder(e.target.value)}/>
          <datalist id="library-move-folders">{folders.map(name => <option key={name} value={name}/>)}</datalist>
          <button className="subtle" disabled={locked || !selected.size} onClick={() => void moveSelected()}>移动</button>
        </span>}
      </div>}
    </div>
    {prompt && <div className="library-prompt" role="alert" ref={promptBox}>
      {stale ? <p>列表已变化，未执行操作。请重新选择。</p> : prompt.action === 'importBookmarks' ? <>
        <p>新增 {prompt.preview.records.length} 条，跳过重复 {prompt.preview.duplicate} 条、无效 {prompt.preview.invalid} 条。不会替换已有收藏。</p>
        {prompt.preview.records.slice(0,3).map(row => <small key={row.url} dir="ltr">{row.title} · {row.url}</small>)}
      </> : <p>{prompt.action === 'clearHistory' ? `清空本机全部 ${rows.length} 条历史记录？包括未显示的记录。` : prompt.action === 'removeHistory' ? `删除所选的 ${prompt.indices.length} 条历史记录？` : prompt.action === 'removeBookmarks' ? `移除所选的 ${prompt.urls.length} 条收藏？` : `移除收藏「${prompt.item.title || prompt.item.url}」？`} 此操作无法撤销。</p>}
      <div className="library-actions">
        <button className="subtle" disabled={busy} onClick={() => setPrompt(null)}>取消</button>
        {!stale && (prompt.action !== 'importBookmarks' || !!prompt.preview.records.length) && <button data-testid="library-confirm"
          className={prompt.action === 'importBookmarks' ? 'primary' : 'primary destructive'} disabled={busy} onClick={() => void apply()}>
          {prompt.action === 'importBookmarks' ? '确认导入' : '确认删除'}
        </button>}
      </div>
    </div>}
    {message && <p role="status" className="library-message">{message}</p>}
    {!prompt && history && selection.indices.size > 0 && selection.revision !== revision && <p role="status" className="library-message">历史已更新，请重新勾选。</p>}
    {!matches.length && <div className="empty"><span>{history ? <Clock3 size={30}/> : <Star size={30}/>}</span>
      <h3>{!rows.length ? (history ? '还没有浏览足迹' : '还没有收藏') : '没有匹配的结果'}</h3>
      <p>{!rows.length ? (history ? '普通标签页的访问记录会显示在这里。' : '在普通网页点击地址栏的星标即可收藏。') : '换个关键词，或重置筛选。'}</p>
      {(!!query || folder !== null) && <button disabled={locked} className="subtle" onClick={() => { setQuery(''); setFolder(null); resetFilter(); }}>重置筛选</button>}
    </div>}
    <div className="collection-list">
      {shown.map(({item,index},i) => {
        const group = history && dayLabel(item.time,now);
        const editing = edit && edit.url === item.url;
        const validTime = item.time > 0 && item.time <= 8640000000000000;
        return <Fragment key={item.url}>
          {group && (i === 0 || group !== dayLabel(shown[i-1].item.time,now)) && <h3 className="library-day">{group}</h3>}
          {editing ? <form className="library-edit" onSubmit={e => { e.preventDefault(); void saveEdit(); }}>
            <label>收藏标题<input autoFocus required maxLength={160} autoComplete="off" value={edit.title} disabled={busy} onChange={e => setEdit({...edit,title:e.target.value})}/></label>
            <label>文件夹<input list="library-folders" maxLength={40} placeholder="输入新名称，留空为未分类" autoComplete="off" value={edit.folder ?? ''} disabled={busy} onChange={e => setEdit({...edit,folder:e.target.value})}/></label>
            <datalist id="library-folders">{folders.map(name => <option key={name} value={name}/>)}</datalist>
            <small dir="ltr">{item.url}</small>
            {edit.revision !== revision && <p>收藏列表已更新，请取消后重新编辑。</p>}
            <div className="library-actions"><button type="button" className="subtle" disabled={busy} onClick={() => setEdit(null)}>取消</button>
            <button className="primary" disabled={busy || edit.revision !== revision || !edit.title.trim()}><Check size={15}/>保存</button></div>
          </form> : <div className={`collection-item${selected.has(index) ? ' checked' : ''}`}>
            <button disabled={locked} onClick={() => navigate(item.url)} title={item.url}>
              <span className="collection-icon">{history ? <Globe2 size={18}/> : <Star size={17}/>}</span>
              <span><strong dir="auto">{item.title || item.url}</strong><small dir="ltr">{item.url}</small>
                {!history && item.folder && <em><Folder size={12}/> {item.folder}</em>}
              </span>
              {validTime && <time>{(history ? shortTime : shortDate).format(item.time)}</time>}
            </button>
            {!readOnly && <label className="library-check"><input type="checkbox" aria-label={`选择 ${item.title || item.url}`} disabled={locked} checked={selected.has(index)} onChange={event => {
              const next = new Set(selected); if (event.target.checked) next.add(index); else next.delete(index);
              setSelection({revision, indices:next}); setMessage('');
            }}/></label>}
            {!readOnly && !history && <button className="icon-btn" disabled={locked} aria-label="编辑收藏" title="编辑标题或文件夹" onClick={() => { setMessage(''); setEdit({...item,revision}); }}><Pencil size={15}/></button>}
            {!readOnly && <button className="icon-btn" aria-label={history ? '删除此记录' : '移除收藏'} disabled={locked}
              onClick={() => ask(history ? { action:'removeHistory', indices:[index], revision } : {action:'removeBookmark', item, revision})}><X size={16}/></button>}
          </div>}
        </Fragment>;
      })}
    </div>
    {matches.length > limit && <button className="subtle library-more" disabled={locked} onClick={() => setLimit(n => n+PAGE_SIZE)}>继续显示（余 {matches.length-limit} 条）</button>}
  </section>;
}
