import { useEffect, useLayoutEffect, useRef, useState, type RefObject } from 'react';
import { Camera, FileDown, PictureInPicture2, Check, ChevronDown, ChevronUp, Copy, Minus, Monitor, Plus, QrCode, Search, Share2, VenetianMask, X } from 'lucide-react';
import { QRCodeSVG } from 'qrcode.react';
import { bridge } from './bridge';
import { webAddress } from './library';
import type { Snapshot, Tab } from './types';
import './page-tools.css';
import { article, Reader, ReadingTools, SiteControls, type Article } from './Reading';

type Invoke = (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
export function pageBinding(state: Snapshot, tab: Tab) {
  return { tabId: tab.id, expectedUrl: tab.url, viewportRevision: state.viewportRevision ?? 0,
    documentRevision: tab.documentRevision ?? 0 };
}
export function pageKey(state: Snapshot, tab: Tab) {
  return JSON.stringify(pageBinding(state, tab));
}

// Parent keys this component by document identity, not by snapshot. Progress,
// downloads, and ad counters must never interrupt or replay an active search.
let sequence = 0;
export function FindBar({ page, inputRef, close }: {
  page: ReturnType<typeof pageBinding>;
  inputRef: RefObject<HTMLInputElement | null>;
  close: () => void;
}) {
  const binding = useRef(page).current;
  const [query, setQuery] = useState('');
  const [composing, setComposing] = useState(false);
  const [result, setResult] = useState<{ active: number; total: number } | null>(null);
  const [problem, setProblem] = useState(false);
  const token = useRef('');
  const sent = useRef('');
  const timeout = useRef<ReturnType<typeof setTimeout> | undefined>(undefined);
  const stop = () => {
    clearTimeout(timeout.current);
    token.current = '';
    if (sent.current) void bridge.invoke('stopFind', { ...binding, token: sent.current }).catch(() => {});
    sent.current = '';
  };
  useLayoutEffect(() => {
    inputRef.current?.focus();
    const off = bridge.onEvent(event => {
      if (event.type !== 'findResult' || event.tabId !== binding.tabId || event.token !== token.current) return;
      clearTimeout(timeout.current);
      setProblem(false);
      setResult({ active: event.active, total: event.total });
    });
    return () => { off(); stop(); };
  }, [binding, inputRef]);
  const run = (direction: 'start' | 'next' | 'previous') => {
    if (!query || composing || !token.current) return;
    const key = token.current;
    sent.current = key;
    setProblem(false);
    clearTimeout(timeout.current);
    const fail = () => { if (token.current === key) setProblem(true); };
    timeout.current = setTimeout(fail, 10000);
    void bridge.invoke('findInPage', { ...binding, token: key, query, direction }).catch(fail);
  };
  useLayoutEffect(() => {
    token.current = '';
    clearTimeout(timeout.current);
    setResult(null); setProblem(false);
    if (!query) { stop(); return; }
    if (composing) return;
    token.current = `search-${++sequence}`;
    const timer = setTimeout(() => run('start'), 140);
    return () => clearTimeout(timer);
  }, [query, composing]);
  return <div className="page-find" data-testid="find-bar" role="search" aria-label="页内查找">
    <Search size={16} aria-hidden="true" />
    <input ref={inputRef} aria-label="在页内查找" placeholder="在页内查找" data-testid="find-query" value={query}
      maxLength={200} autoComplete="off" autoCapitalize="off" autoCorrect="off" spellCheck={false} enterKeyHint="search"
      onChange={e => setQuery(e.target.value)} onCompositionStart={() => setComposing(true)} onCompositionEnd={() => setComposing(false)}
      onKeyDown={event => {
        if (composing || event.nativeEvent.isComposing || event.keyCode === 229) return;
        if (event.key === 'Escape') { event.preventDefault(); close(); }
        if (event.key === 'Enter') {
          event.preventDefault();
          if (problem) run('start');
          else if (result?.total) run(event.shiftKey ? 'previous' : 'next');
        }
      }} />
    <output data-testid="find-count" aria-live="polite">{!query || composing ? '' : problem ? '请重试' : !result ? '…' :
      result.total === 0 ? '未找到' : `${result.active} / ${result.total}`}</output>
    <button type="button" className="icon-btn" disabled={!result?.total || problem} aria-label="上一个匹配" title="上一个匹配 (Shift+Enter)" onClick={() => run('previous')}><ChevronUp size={18} /></button>
    <button type="button" className="icon-btn" disabled={!result?.total || problem} aria-label="下一个匹配" title="下一个匹配 (Enter)" onClick={() => run('next')}><ChevronDown size={18} /></button>
    <button type="button" className="icon-btn" aria-label="关闭查找" title="关闭查找 (Esc)" onClick={close}><X size={17} /></button>
  </div>;
}

export function PageTools({ state, tab, invoke, openFind, openTranslation, back, clearIcon }: {
  state: Snapshot; tab: Tab; invoke: Invoke; openFind: () => void; openTranslation: () => void; back: () => void; clearIcon: (origin:string)=>void;
}) {
  const [reading,setReading] = useState<Article | null>(null);
  const [readMessage,setReadMessage] = useState('');
  const [saveMessage,setSaveMessage]=useState('');
  const [commandMessage,setCommandMessage]=useState('');
  const [siteMessage, setSiteMessage] = useState('');
  const [showQR, setShowQR] = useState(false);
  const [copied, setCopied] = useState(false);
  const [busy, setBusy] = useState(false);
  const mounted = useRef(true);
  useEffect(() => { mounted.current = true; return () => { mounted.current = false; }; }, []);
  useEffect(() => {
    if (!copied) return;
    const timer = setTimeout(() => setCopied(false), 2500);
    return () => clearTimeout(timer);
  }, [copied]);
  const page = pageBinding(state, tab);
  const zoom = tab.zoom ?? 100;
  const android = state.platform === 'android';
  const host = webAddress(tab.url)?.hostname;
  if (!host || tab.error || tab.loading) return <p className="panel-description">{tab.loading ? '网页加载中，完成后即可使用页面工具。' : '打开网页后即可使用页面工具。'}</p>;
  if (reading && !tab.isPrivate) return <Reader data={reading} host={host} back={back}/>;
  const qrAllowed = !tab.isPrivate && new TextEncoder().encode(tab.url).length <= 1200;
  async function change(action: string, payload = {}) {
    if (busy) return;
    setBusy(true);
    if (action === 'savePage') setSaveMessage('请确认保存位置…');
    if (action === 'clearSiteData') setSiteMessage('');
    if (action === 'readArticle') setReadMessage('正在从本页提取正文…');
    try {
      const value = await invoke(action, { ...page, ...payload });
      if (!mounted.current) return;
      if (action === 'readArticle') {
        if (article(value)) setReading(value);
        else setReadMessage(value === undefined ? '读取失败，请稍后再试。' : '未找到足够的正文，请在文章页试试。');
      }
      if (action === 'savePage') setSaveMessage(value===true ? (android && (payload as {format:string}).format==='pdf' ? '已打开系统打印，请选择“另存为 PDF”。':'已保存到所选位置。') : value===false ? '已取消保存。' : '保存未完成。');
      if (action === 'runUserScriptCommand') setCommandMessage(value === true ? '已执行脚本命令。' : value === false ? '命令未执行，请刷新网页后重试。' : '命令未执行。');
      if (action === 'copyScreenshot') setSaveMessage(value === true ? '已复制可见区域截图到剪贴板。' : value === undefined ? '' : '复制未完成。');
      if (value === undefined) return;
      if (action === 'videoControl' && value===true) back();
      if (action === 'copyLink') setCopied(true);
      if (action === 'clearSiteData' && value === true) {
        clearIcon(new URL(tab.url).origin);
        setSiteMessage('已清理。仍在打开的网页可能重新写入数据。');
      }
      if (action === 'setDesktopMode' || action === 'immersive' || action === 'searchSelection') back();
    } finally { if (mounted.current) setBusy(false); }
  }
  return <section className="page-tools" data-testid="page-tools">
    <section className="tool-group" aria-labelledby="tool-group-read" data-testid="tool-group-read">
      <h3 className="tool-group-title" id="tool-group-read">查找与阅读</h3>
      <div className="tool-card">
        <span className="tool-site" dir="ltr">{host}</span>
        <button className="tool-action" data-testid="open-find" onClick={openFind}><Search size={18} />在页内查找{!android && <kbd>Ctrl F</kbd>}</button>
        {!tab.isPrivate && <ReadingTools state={state} tab={tab} busy={busy} change={change} message={readMessage} openTranslation={openTranslation} />}
        <div className="tool-zoom">
          <span>{android ? '文字缩放' : '网页缩放'}</span>
          <div>
            <button aria-label="缩小网页" data-testid="zoom-out" disabled={busy || zoom <= 50} onClick={() => void change('setSiteZoom', { zoom: zoom - 10 })}><Minus size={16} /></button>
            <button aria-label="重置缩放" title="恢复到 100%" data-testid="zoom-reset" disabled={busy || zoom === 100} onClick={() => void change('setSiteZoom', { zoom: 100 })}>{zoom}%</button>
            <button aria-label="放大网页" data-testid="zoom-in" disabled={busy || zoom >= 200} onClick={() => void change('setSiteZoom', { zoom: zoom + 10 })}><Plus size={16} /></button>
          </div>
        </div>
        <p>{tab.isPrivate ? '仅在这组无痕标签内生效。' : '自动记住本站的比例。点百分比可恢复默认。'}</p>
      </div>
    </section>
    <section className="tool-group" aria-labelledby="tool-group-share" data-testid="tool-group-share">
      <h3 className="tool-group-title" id="tool-group-share">分享与保存</h3>
      <div className="tool-card">
        {tab.isPrivate ? <div className="tool-private"><VenetianMask size={24} /><strong>无痕浏览</strong><p>此处不提供链接复制、分享或二维码。</p></div> : <>
          <strong>分享当前网页</strong>
          <div className="tool-link" dir="ltr">{tab.url}</div>
          <p>链接可能包含个人信息或访问凭证，分享前请核对完整网址。</p>
          <div className="tool-share">
            <button className="subtle" data-testid="copy-link" disabled={busy} onClick={() => void change('copyLink')}>
              {copied ? <Check size={16} /> : <Copy size={16} />}{copied ? '已复制' : '复制链接'}
            </button>
            <button className="subtle" data-testid="search-selection" disabled={busy} onClick={() => void change('searchSelection')}>
              <Search size={16} />搜索选中文本
            </button>
            {android && <button className="subtle" data-testid="share-link" disabled={busy} onClick={() => void change('shareLink')}><Share2 size={16} />系统分享</button>}
            {qrAllowed && <button className="subtle" data-testid="toggle-qr" aria-expanded={showQR} onClick={() => setShowQR(q => !q)}><QrCode size={16} />{showQR ? '收起二维码' : '生成二维码'}</button>}
          </div>
          {!qrAllowed && <p>网址太长，无法生成易于扫描的二维码。请改用复制链接。</p>}
          {showQR && qrAllowed && <figure className="tool-qr" data-testid="link-qr">
            <QRCodeSVG value={tab.url} size={300} marginSize={4} level="M" title="当前网址的二维码" />
            <figcaption>在本机生成，扫码打开此链接</figcaption>
          </figure>}
        </>}
      </div>
      {!tab.isPrivate && !!tab.scriptCommands?.length && <div className="tool-card" data-testid="script-commands">
        <strong>用户脚本命令</strong>
        {tab.scriptCommands.map(command => (
          <button key={command.id} className="tool-action" data-testid="script-command" disabled={busy}
            onClick={() => void change('runUserScriptCommand', { commandId: command.id })}>{command.caption}</button>
        ))}
        <p>由当前页面的用户脚本注册，重新加载网页后需重新注册。</p>
        {commandMessage && <p role="status" data-testid="script-command-message">{commandMessage}</p>}
      </div>}
      {!tab.isPrivate && <div className="tool-card" data-testid="export-tools">
        <strong>视频与保存</strong>
        {android ? <p>点网页播放器的全屏按钮，再从上方选择横竖屏、画中画或双击跳转。关闭无痕标签后可用。</p> :
          <button className="tool-action" disabled={busy} onClick={()=>void change('videoControl',{command:'pip'})}><PictureInPicture2 size={17}/>视频画中画</button>}
        <p>在「浏览足迹 → 继续观看」查看支持续播的视频。直播和跨站嵌入播放器可能不可用。</p>
        <button className="tool-action" data-testid="save-png" disabled={busy} onClick={()=>void change('savePage',{format:'png'})}><Camera size={17}/>保存网页长截图</button>
        <button className="tool-action" data-testid="save-viewport" disabled={busy} onClick={()=>void change('savePage',{format:'png',viewport:true})}><Camera size={17}/>保存可见区域截图</button>
        {!android && <button className="tool-action" data-testid="copy-viewport" disabled={busy} onClick={()=>void change('copyScreenshot',{viewport:true})}><Copy size={17}/>复制可见截图</button>}
        <button className="tool-action" data-testid="save-pdf" disabled={busy} onClick={()=>void change('savePage',{format:'pdf'})}><FileDown size={17}/>{android?'打印 / 另存为 PDF':'保存网页 PDF'}</button>
        <p>仅保存当前已加载的网页内容，可能包含个人信息。超长网页请使用 PDF。</p>
        {saveMessage && <p role="status" data-testid="save-message">{saveMessage}</p>}
      </div>}
    </section>
    {!tab.isPrivate && <section className="tool-group" aria-labelledby="tool-group-site" data-testid="tool-group-site">
      <h3 className="tool-group-title" id="tool-group-site">站点</h3>
      {android && <div className="tool-card">
        <button className="tool-action" data-testid="toggle-desktop" aria-pressed={!!tab.desktopMode} disabled={busy}
          onClick={() => void change('setDesktopMode', { enabled: !tab.desktopMode })}>
          <Monitor size={18} />{tab.desktopMode ? '切回移动版' : '请求桌面网站'}</button>
        <p>仅作用于当前标签，会刷新网页。请先保存未提交的内容。</p>
      </div>}
      <SiteControls state={state} tab={tab} busy={busy} change={change} message={siteMessage}/>
    </section>}
  </section>;
}
