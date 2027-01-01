import { useCallback, useEffect, useLayoutEffect, useMemo, useRef, useState, type ReactNode } from 'react';
import {
  ArrowUpRight, CalendarDays, Check, ChevronDown, ChevronRight, ChevronUp, CircleHelp,
  Download, Globe2, ImagePlus, LayoutGrid, Minus, Palette, Pencil, Plus, RotateCcw, Search,
  Star, Trash2, Undo2, X,
} from 'lucide-react';
import { bridge } from './bridge';
import HeroSearch from './HeroSearch';
import { label, webAddress } from './library';
import {
  defaultStartSettings, isWallpaperImage, MAX_LINKS, MAX_NAME, moveLink, presets, readStartSettings,
  saveStartSettings, validateLinks, type Preset, type StartLink, type StartSettings, type Wallpaper,
} from './start-settings';
import type { Snapshot } from './types';
import './start-page.css';

type Props = {
  state: Snapshot;
  search: string;
  setSearch: (value: string) => void;
  switchTo: (item: import('./library').Suggestion) => void;
  navigate: (value: string) => void;
  openPanel: (name: 'bookmarks' | 'proxy' | 'downloads' | 'history', tab?: 'visits' | 'queries') => void;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  greeting: string;
  landscape: ReactNode;
  icons: Record<string, string>;
  onEditing?: (open: boolean) => void;
  /** 设置页「在首页编辑」的深链：挂载后直接打开自定义首页对话框。 */
  openCustomize?: boolean;
  onCustomizeOpened?: () => void;
};
const date = new Intl.DateTimeFormat('zh-CN', { month: 'long', day: 'numeric', weekday: 'long' });
const tones: Record<string, string> = {
  'github.com': 'ink', 'www.bilibili.com': 'pink', 'www.zhihu.com': 'blue', 'sspai.com': 'red',
};

function SiteMark({ link, icons }: { link: StartLink; icons: Props['icons'] }) {
  const { hostname, origin } = new URL(link.url);
  const source = icons[origin];
  const [failed, setFailed] = useState('');
  const cached = source && source !== failed && source.length <= 12000 && /^data:image\/png;base64,iVBORw0KGgo[A-Za-z0-9+/]+={0,2}$/.test(source);
  return <span className="site-mark" data-tone={tones[hostname]} aria-hidden="true">
    {cached ? <img src={source} alt="" onError={() => setFailed(source)} /> : Array.from(link.name)[0].toUpperCase()}
  </span>;
}

function Scene({ wallpaper, landscape }: { wallpaper: Wallpaper; landscape?: ReactNode }) {
  return <div className="start-scene" data-scene={wallpaper.kind} aria-hidden="true">
    {wallpaper.kind === 'custom' ? <img src={wallpaper.image} alt="" draggable={false}
      onError={event => { event.currentTarget.style.visibility = 'hidden'; }}
      onLoad={event => { event.currentTarget.style.visibility = ''; }} /> :
      wallpaper.kind === 'mountain' && landscape ? landscape :
      <svg viewBox="0 0 800 300" preserveAspectRatio="xMidYMid slice" fill="currentColor">
        {wallpaper.kind === 'tide' ? <>
          <circle cx="528" cy="92" r="29" fill="#fffbec" />
          <path d="M0 159Q170 178 385 151T800 157V300H0Z" opacity=".28" />
          <path d="M0 198C195 120 406 226 573 185S729 152 800 163V300H0Z" opacity=".43" />
          <path d="M0 272C144 189 272 196 454 238S672 200 800 204V300H0Z" opacity=".64" />
          <path d="M472 162h99m-67 7h53m-42 8h26" stroke="#fff" strokeLinecap="round" opacity=".65" />
        </> : <>
          <circle cx="525" cy="87" r="24" fill="#fff1d7" />
          {wallpaper.kind === 'dusk' && <path d="m384 92 77-26m-43 44 42-14m113-34 38-13M656 131l78-27" stroke="#fff" opacity=".5" />}
          <path d="M0 203 101 155 189 229 306 134 401 202 517 154 570 185 646 119 800 193V300H0Z" opacity=".42" />
          <path d="M0 247 142 191 299 249 408 210 477 238 592 157 657 201 737 147 800 185V300H0Z" opacity=".7" />
          <path d="M0 283Q162 222 384 270T800 211V300H0Z" />
        </>}
      </svg>}
  </div>;
}

export function StartPage({ state, search, setSearch, navigate, switchTo, openPanel, invoke, greeting, landscape, icons, onEditing, openCustomize, onCustomizeOpened }: Props) {
  const [saved, setSaved] = useState(() => readStartSettings());
  const [draft, setDraft] = useState<StartSettings | null>(null);
  useEffect(() => {
    if (!openCustomize) return;
    setDraft(saved);
    onCustomizeOpened?.();
  }, [openCustomize]);
  const { layout, wallpaper, links } = draft ?? saved;
  const close = useCallback(() => setDraft(null), []);
  const split = greeting.indexOf('，') + 1;
  const downloading = state.downloads.filter(item => item.status === 'downloading').length;
  const engine = state.settings.searchEngine === 'bing'
    ? 'Bing'
    : state.settings.searchEngine === 'duckduckgo'
      ? 'DuckDuckGo'
      : (() => {
          try {
            return new URL((state.settings.searchTemplate ?? '').replace('%s', 'mica')).hostname.replace(/^www\./, '') || '自定义搜索';
          } catch { return '自定义搜索'; }
        })();
  return <div className="home-page start-page" data-testid="start-page" data-layout={layout} data-wallpaper={wallpaper.kind}>
    <div className="start-frame">
      <header className="start-dateline">
        <span><CalendarDays size={15} />{date.format(new Date())}</span>
        <button className="subtle" data-testid="start-customize" aria-haspopup="dialog" onClick={() => setDraft(saved)}>
          <Palette size={15} />自定义首页
        </button>
      </header>
      <section className="start-hero">
        <Scene wallpaper={wallpaper} landscape={landscape} />
        <div className="start-content">
          {layout === 'standard' && <h1>{greeting.slice(0, split)}<span>{greeting.slice(split)}</span></h1>}
          <HeroSearch state={state} search={search} setSearch={setSearch} navigate={navigate} switchTo={switchTo} engine={engine}
            onManageQueries={() => openPanel('history', 'queries')} />
        </div>
      </section>
      <section className="start-links">
        <div className="start-heading">
          <h2>快捷网站</h2>
          <button data-testid="start-bookmarks" onClick={() => openPanel('bookmarks')}><Star size={14} />全部收藏<ArrowUpRight size={14} /></button>
        </div>
        {links.length ? <div className="quick-links">
          {links.map((link, index) => <button className="quick-link" data-testid={`start-link-${index}`} key={link.url}
            title={link.url} aria-label={link.name} onClick={() => navigate(link.url)}>
            <SiteMark link={link} icons={icons} />
            <span><strong dir="auto">{link.name}</strong><small dir="ltr">{new URL(link.url).host.replace(/^www\./, '')}</small></span>
            <ArrowUpRight size={15} />
          </button>)}
        </div> : <button className="start-empty" onClick={() => setDraft(saved)}><Plus size={17} />设置快捷网站</button>}
      </section>
      <div className="start-tools">
        <button data-testid="start-proxy" onClick={() => openPanel('proxy')} data-connected={state.proxy.enabled}>
          <Globe2 size={21} /><span>连接与订阅<small>{state.platform === 'android' && state.proxy.blocked ? '已阻止直连'
            : state.platform === 'android' && state.proxy.connecting ? '正在切换网络' : state.proxy.enabled ? '代理已连接' : '代理未连接'}</small></span><ChevronRight size={16} />
        </button>
        <button data-testid="start-downloads" onClick={() => openPanel('downloads')}>
          <Download size={21} /><span>下载中心<small>{downloading ? `${downloading} 个任务下载中` : '暂无进行中的任务'}</small></span><ChevronRight size={16} />
        </button>
      </div>
      {state.platform === 'preview' && <p className="preview-note"><CircleHelp size={14} />界面预览 · 浏览网页、下载与代理请使用 Windows 或 Android 应用</p>}
    </div>
    {draft && <StartEditor state={state} icons={icons} invoke={invoke} draft={draft} change={setDraft}
      save={setSaved} close={close} onEditing={onEditing} />}
  </div>;
}

type EditorProps = Pick<Props, 'state' | 'icons' | 'invoke' | 'onEditing'> & {
  draft: StartSettings;
  change: (next: StartSettings) => void;
  save: (next: StartSettings) => void;
  close: () => void;
};

function StartEditor({ state, icons, invoke, draft, change, save, close, onEditing }: EditorProps) {
  const modal = useRef<HTMLDialogElement>(null);
  const [history, setHistory] = useState<StartSettings[]>([]);
  const [edit, setEdit] = useState<(StartLink & { index: number }) | null>(null);
  const [reset, setReset] = useState(false);
  const [picking, setPicking] = useState(false);
  const [error, setError] = useState('');
  const { links, wallpaper, layout } = draft;
  const nested = !!edit || reset;
  const back = useCallback(() => {
    if (nested) { setEdit(null); setReset(false); setError(''); }
    else close();
  }, [nested, close]);

  // A native dialog traps keyboard focus and makes the toolbar and sidebar inert.
  // Close it and release the native overlay even when a tab switch unmounts us.
  useLayoutEffect(() => {
    const node = modal.current!;
    node.showModal();
    onEditing?.(true);
    return () => { node.close(); onEditing?.(false); };
  }, [onEditing]);
  useLayoutEffect(() => {
    const off = bridge.onEvent(event => {
      if (event.type === 'ui' && (event.command === 'backOverlay' || event.command === 'escape')) back();
    });
    // Editing or removing a row can unmount the focused element. Catch Escape
    // before the shell even when the event target is temporarily the document.
    const escape = (event: KeyboardEvent) => {
      if (event.key !== 'Escape' || event.isComposing || event.defaultPrevented) return;
      event.preventDefault();
      if (!event.repeat) back();
    };
    window.addEventListener('keydown', escape, true);
    return () => { off(); window.removeEventListener('keydown', escape, true); };
  }, [back]);

  function update(next: Partial<StartSettings>) {
    setHistory(previous => [...previous.slice(-9), draft]);
    setError('');
    change({ ...draft, ...next });
  }
  function undo() {
    if (!history.length) return;
    change(history[history.length - 1]);
    setHistory(history.slice(0, -1));
    setError('');
  }
  function commit() {
    try { save(saveStartSettings(draft)); close(); }
    catch { setError('未能写入本机存储。更改仍在，请检查可用空间或换用预设壁纸后重试。'); }
  }
  async function pickWallpaper() {
    if (picking) return;
    setPicking(true); setError('');
    try {
      const result = await invoke('pickWallpaper', { tabId: state.activeId });
      if (result === null || !modal.current?.open) return;
      if (!isWallpaperImage(result)) throw new Error();
      const image = new Image();
      image.src = result;
      await image.decode();
      if (modal.current?.open) update({ wallpaper: { kind: 'custom', image: result } });
    } catch {
      if (modal.current?.open) setError(state.platform === 'preview' ? '请在 Mica 应用中选择本地图片。' : '无法读取图片，请尝试其他图片。');
    } finally { if (modal.current?.open) setPicking(false); }
  }
  function applyLink() {
    if (!edit) return;
    const rows = links.slice();
    rows[edit.index] = { name: edit.name.trim(), url: edit.url.trim() };
    try { update({ links: validateLinks(rows) }); setEdit(null); }
    catch (reason) { setError(reason instanceof Error ? reason.message : '请检查网站名称和网址。'); }
  }
  function selectBookmark(value: string) {
    const item = state.bookmarks[Number(value)];
    const url = webAddress(item?.url);
    if (!edit || !value || !url) return;
    setEdit({ index: edit.index, name: label(item.title, MAX_NAME) || label(url.hostname, MAX_NAME), url: url.href });
    setError('');
  }
  const adding = edit?.index === links.length;
  const editing = !!edit;
  const choices = useMemo(() => editing && state.bookmarks.map((item, index) => {
    const address = webAddress(item.url);
    return <option key={index} value={index} disabled={!address}>
      {label(item.title || item.url, 60)}{address && ` · ${address.host}`}
    </option>;
  }), [editing, state.bookmarks]);
  return <dialog className="start-editor" ref={modal} data-testid="start-editor" aria-labelledby="start-title"
    onCancel={event => { event.preventDefault(); back(); }}>
    <header>
      <h2 id="start-title">{edit ? adding ? '添加快捷网站' : '编辑快捷网站' : reset ? '恢复默认首页？' : '自定义首页'}</h2>
      {!nested && <button data-testid="start-undo" disabled={picking || !history.length} onClick={undo}><Undo2 size={16} />撤销</button>}
      <button className="icon-btn" aria-label={nested ? '返回自定义首页' : '取消自定义首页'} onClick={back}><X size={19} /></button>
    </header>
    {edit ? <form className="start-fields" id="start-link-form" autoComplete="off" onSubmit={event => { event.preventDefault(); applyLink(); }}>
      <label>从收藏选择
        <select data-testid="start-bookmark" disabled={!state.bookmarks.length} value="" onChange={event => selectBookmark(event.target.value)}>
          <option value="" disabled>{state.bookmarks.length ? '选择后填入名称和网址' : '还没有收藏'}</option>
          {choices}
        </select>
      </label>
      <label>网站名称<input data-testid="start-name" value={edit.name} maxLength={MAX_NAME} placeholder="例如：我的书架"
        onChange={event => { setError(''); setEdit({ ...edit, name: event.target.value }); }} /></label>
      <label>网址<input data-testid="start-url" inputMode="url" dir="ltr" spellCheck={false} autoCapitalize="off" autoCorrect="off"
        value={edit.url} maxLength={8192} placeholder="https://example.com/"
        onChange={event => { setError(''); setEdit({ ...edit, url: event.target.value }); }} /></label>
      <p>快捷网站独立保存，不会修改收藏。</p>
    </form> : reset ? <div className="start-fields">
      <p>将换回远山壁纸、标准布局和最初的四个快捷网站。点击「保存」后才会替换本机设置。</p>
    </div> : <div className="start-fields" inert={picking}>
      <section>
        <h3>布局</h3>
        <div className="start-layout">
          {(['standard', 'compact'] as const).map(value => <button key={value} data-testid={`start-layout-${value}`}
            aria-pressed={layout === value} onClick={() => layout !== value && update({ layout: value })}>
            {value === 'standard' ? <><LayoutGrid size={16} />标准</> : <><Minus size={16} />简洁</>}
          </button>)}
        </div>
      </section>
      <section>
        <h3>壁纸</h3>
        <div className="start-walls">
          {(Object.keys(presets) as Preset[]).map(kind => <button key={kind} data-testid={`start-wallpaper-${kind}`}
            aria-pressed={wallpaper.kind === kind} onClick={() => kind !== wallpaper.kind && update({ wallpaper: { kind } })}>
            <Scene wallpaper={{ kind }} />{presets[kind]}
          </button>)}
          <button data-testid="start-pick-wallpaper" aria-pressed={wallpaper.kind === 'custom'} onClick={() => void pickWallpaper()}>
            {wallpaper.kind === 'custom' ? <Scene wallpaper={wallpaper} /> : <span><ImagePlus size={19} /></span>}
            {picking ? '读取中' : wallpaper.kind === 'custom' ? '更换图片' : '本地图片'}
          </button>
        </div>
      </section>
      <section>
        <div className="start-heading"><h3>快捷网站 <small>{links.length} / {MAX_LINKS}</small></h3>
          <button data-testid="start-add" disabled={links.length >= MAX_LINKS}
            onClick={() => { setError(''); setEdit({ index: links.length, name: '', url: '' }); }}><Plus size={16} />添加</button>
        </div>
        {links.map((link, index) => <div className="start-row" key={link.url}>
          <button data-testid={`start-edit-${index}`} aria-label={`编辑 ${link.name}`} title={link.url}
            onClick={() => { setError(''); setEdit({ ...link, index }); }}>
            <SiteMark link={link} icons={icons} /><span dir="auto">{link.name}</span><Pencil size={14} />
          </button>
          <button className="icon-btn" data-testid={`start-up-${index}`} disabled={!index} title="上移" aria-label={`上移 ${link.name}`}
            onClick={() => update({ links: moveLink(links, index, -1) })}><ChevronUp size={17} /></button>
          <button className="icon-btn" data-testid={`start-down-${index}`} disabled={index === links.length - 1} title="下移" aria-label={`下移 ${link.name}`}
            onClick={() => update({ links: moveLink(links, index, 1) })}><ChevronDown size={17} /></button>
          <button className="icon-btn" data-testid={`start-remove-${index}`} title="移除" aria-label={`移除 ${link.name}`}
            onClick={() => update({ links: links.filter(row => row !== link) })}><Trash2 size={15} /></button>
        </div>)}
      </section>
      <p>设置只保存在这台设备上，仅用于普通标签页。</p>
    </div>}
    {error && <p className="start-error" data-testid="start-error" role="alert">{error}</p>}
    <footer>
      {!nested && <button data-testid="start-reset" disabled={picking} onClick={() => { setError(''); setReset(true); }}><RotateCcw size={15} />恢复默认</button>}
      <button className="subtle" data-testid={nested ? 'start-back' : 'start-cancel'} onClick={back}>取消</button>
      {edit ? <button className="primary" type="submit" form="start-link-form" data-testid="start-apply">完成</button> :
        reset ? <button className="primary" data-testid="start-reset-confirm" onClick={() => { update(defaultStartSettings()); setReset(false); }}>确认恢复</button> :
        <button className="primary" data-testid="start-save" disabled={picking} onClick={commit}><Check size={16} />保存</button>}
    </footer>
  </dialog>;
}
