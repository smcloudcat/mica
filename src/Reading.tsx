import { useEffect, useLayoutEffect, useRef, useState } from 'react';
import { AlignLeft, ArrowLeft, ArrowUp, BookOpen, Languages, Maximize, Minus, Plus, ShieldCheck, Trash2 } from 'lucide-react';
import { webAddress } from './library';
import type { Snapshot, Tab } from './types';
import './reading.css';

export type Article = {title:string; paragraphs:string[]; truncated:boolean};
export function article(value: unknown): value is Article {
  if (!value || typeof value !== 'object') return false;
  const {title,paragraphs,truncated} = value as Article;
  return typeof title === 'string' && title.length <= 240 && typeof truncated === 'boolean' &&
    Array.isArray(paragraphs) && paragraphs.length > 0 && paragraphs.length <= 800 &&
    paragraphs.every(s => typeof s === 'string') && paragraphs.reduce((n,s)=>n+s.length,0) <= 100000;
}
const storageKey = 'mica.reader-style.v1';
const spacing = [1.55,1.85,2.15];
const papers = ['auto','sand','slate'];
const normal = {size:19, gap:1, serif:false, paper:'auto'};
function storedStyle() {
  try {
    const raw = JSON.parse(localStorage.getItem(storageKey) || 'null');
    if (raw && Number.isInteger(raw.size) && raw.size >= 14 && raw.size <= 32 && [0,1,2].includes(raw.gap) &&
      typeof raw.serif === 'boolean' && papers.includes(raw.paper))
      return {size:Number(raw.size),gap:Number(raw.gap),serif:Boolean(raw.serif),paper:String(raw.paper)};
  } catch { /* fallback if persistent storage is unavailable */ }
  return normal;
}
export function Reader({data, host, back}: {data:Article;host:string;back:()=>void}) {
  const [style, setStyle] = useState(storedStyle);
  const top = useRef<HTMLDivElement>(null);
  const [progress,setProgress] = useState(0);
  useLayoutEffect(()=>{
    const page = top.current?.closest<HTMLElement>('.panel-page');
    if (!page) return;
    page.scrollTop = 0;
    const sync = () => setProgress(page.scrollHeight <= page.clientHeight ? 100 : Math.min(100,Math.round(page.scrollTop/(page.scrollHeight-page.clientHeight)*100)));
    const observer = new ResizeObserver(sync);
    observer.observe(page); observer.observe(top.current!);
    page.addEventListener('scroll',sync,{passive:true}); sync();
    return ()=>{observer.disconnect(); page.removeEventListener('scroll',sync);};
  },[]);
  useEffect(()=>{try { localStorage.setItem(storageKey,JSON.stringify(style)); } catch { /* memory only */ }},[style]);
  function change(patch:Partial<typeof normal>) { setStyle(old=>({...old,...patch})); }
  return <div className="reader" data-paper={style.paper} ref={top} data-testid="reader">
    <div className="reader-actions">
      <button className="reader-back" onClick={back} data-testid="reader-exit"><ArrowLeft size={16}/>返回原网页</button>
      <div className="reader-prefs">
        <button aria-label="减小字号" disabled={style.size<=14} onClick={()=>change({size:style.size-1})}><Minus size={16}/></button>
        <output data-testid="reader-size">{style.size}px</output>
        <button data-testid="reader-plus" aria-label="增大字号" disabled={style.size>=32} onClick={()=>change({size:style.size+1})}><Plus size={16}/></button>
        <button onClick={()=>change({serif:!style.serif})} aria-pressed={style.serif} title="切换字体">{style.serif?'宋体':'黑体'}</button>
        <button onClick={()=>change({gap:(style.gap+1)%3})} aria-label="调整行距" title="调整行距"><AlignLeft size={15}/>{['紧凑','适中','宽松'][style.gap]}</button>
        <button onClick={()=>change({paper:papers[(papers.indexOf(style.paper)+1)%3]})} aria-label="切换纸色">{['随主题','暖纸','夜读'][papers.indexOf(style.paper)]}</button>
      </div>
      <span className="read-progress" style={{width:`${progress}%`}}/>
    </div>
    <article style={{fontSize:style.size,lineHeight:spacing[style.gap]}} className={style.serif?'reader-serif':''}>
      <div className="reader-source"><BookOpen size={15}/> {host} <span>本机提取 · 纯文本</span></div>
      <h1 dir="auto">{data.title || host}</h1>
      {data.paragraphs.map((p,i)=><p key={i} dir="auto">{p}</p>)}
      {data.truncated && <small>已到阅读长度上限，剩余内容请返回原网页查看。</small>}
      <footer><button onClick={()=>top.current?.closest('.panel-page')?.scrollTo(0,0)}><ArrowUp size={16}/>回到开头</button>
        <button onClick={back}>返回原网页</button></footer>
    </article>
  </div>;
}

function translationSource(raw:string) {
  const url = webAddress(raw), source = raw.split(/[?#]/,1)[0];
  const host = url?.hostname ?? '';
  if (!url || url.protocol!=='https:' || !host.includes('.') || host.endsWith('.') || host.includes(':') || source.length>1600 ||
      /(?:^|\.)(?:\d+|0x[a-f\d]+|localhost|internal|local|home|lan|test|invalid|example|localdomain|onion|arpa|corp|private|intranet|alt)$/i.test(host)) return '';
  return source;
}
type Props = {
  state:Snapshot; tab:Tab; busy:boolean;
  change:(action:string, payload?:Record<string,unknown>)=>Promise<void>;
  message:string;
};
export function ReadingTools({state,tab,busy,change,message}:Props) {
  const [translate,setTranslate] = useState(false);
  const [target,setTarget] = useState('zh-CN');
  const source = translationSource(tab.url);
  return <>
    <button className="tool-action" data-testid="open-reader" disabled={busy} onClick={()=>void change('readArticle')}><BookOpen size={17}/>阅读模式</button>
    {message && <p role="status" data-testid="reader-message">{message}</p>}
    {state.platform==='android' && <>
      <button className="tool-action" data-testid="enter-immersive" disabled={busy} onClick={()=>void change('immersive',{enabled:true})}><Maximize size={17}/>全屏浏览</button>
      <p>收起浏览器工具栏。按系统返回键退出全屏。</p>
    </>}
    <button className="tool-action" data-testid="open-translate" aria-expanded={translate} disabled={busy||!source} onClick={()=>setTranslate(v=>!v)}>
      <Languages size={17}/>{translate?'收起翻译':'翻译网页'}</button>
    {!source && <p>仅支持公开的 HTTPS 网页，不转交本地网址或 IP 地址。</p>}
    {translate && source && <section className="translate-review">
      <label>目标语言<select aria-label="目标语言" value={target} onChange={e=>setTarget(e.target.value)}>
        <option value="zh-CN">简体中文</option><option value="zh-TW">繁體中文</option><option value="en">English</option><option value="ja">日本語</option>
      </select></label>
      <p>确认后将在新标签页打开 Google 翻译，并向其提供以下网址。已移除查询参数和片段，译文可能与原页不同。路径也可能含私人信息，请先核对。</p>
      <div className="tool-link" data-testid="translation-source" dir="ltr">{source}</div>
      <button className="primary" disabled={busy} data-testid="confirm-translate" onClick={()=>void change('translatePage',{target,source})}>确认并打开 Google 翻译</button>
    </section>}
  </>;
}
export function SiteControls({state,tab,busy,change,message}:Props) {
  const android = state.platform==='android';
  const media = tab.mediaPermission ?? 'denied';
  return <section className="tool-card site-controls" data-testid="site-controls">
    <strong><ShieldCheck size={18}/>本站权限与数据</strong>
    <span dir="ltr">{webAddress(tab.url)?.origin}</span>
    <p>摄像头与麦克风：{({ask:'使用前询问',block:'本次会话阻止',allow:'本次会话已允许',denied:'始终拒绝'})[media]}。网页定位和通知默认拒绝。</p>
    {!android && media !== 'denied' && <>
      <button className="subtle" data-testid="change-media" disabled={busy}
        onClick={()=>void change('setSiteMedia',{mode:media==='ask'?'block':'ask'})}>
        {media==='ask'?'本次会话阻止':media==='allow'?'撤销授权并恢复询问':'恢复询问'}</button>
      <p>仅影响之后的请求。要停止现有采集，请关闭或刷新同源网页。</p>
    </>}
    <hr/>
    <div className="tool-danger" data-testid="site-danger">
      <strong>清理站点数据</strong>
      <p>{!state.siteClearAvailable?'当前系统 WebView 不支持按站点清理。不会改为清空全部数据。':android?
        '系统按站点清理，包括同一主域及其子域的数据和 Cookie，可能导致退出登录。':
        '仅清理当前来源的本地存储、数据库和离线数据。不删除 Cookie、HTTP 缓存、历史或权限，不保证退出登录。'}</p>
      <button className="subtle danger-button" disabled={busy||!state.siteClearAvailable} data-testid="clear-site" onClick={()=>void change('clearSiteData')}>
        <Trash2 size={15}/>{android?'清理站点数据…':'清理本站本地数据…'}</button>
      {message && <p role="status" data-testid="site-message">{message}</p>}
    </div>
  </section>;
}
