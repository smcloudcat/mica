import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react';
import { Clapperboard, Play, Trash2 } from 'lucide-react';
import { bridge } from './bridge';
import { webAddress } from './library';
import type { Snapshot, Tab } from './types';
import { pageBinding } from './PageTools';
import './watch.css';

export type Sample = {position:number; duration:number; playing:boolean};
export type Watch = Omit<Sample,'playing'> & {url:string; time:number};
const storageKey = 'mica.watch.v1';
const preference = 'mica.rememberVideo';
function sample(value:unknown): value is Sample {
  const v = value as Sample;
  return !!v && typeof v.playing==='boolean' && Number.isFinite(v.position) && Number.isFinite(v.duration) &&
    v.duration >= 1 && v.duration <= 604800 && v.position >= 0 && v.position <= v.duration;
}
function load():Watch[] {
  try {
    const data = localStorage.getItem(storageKey);
    if (!data || data.length>750000) return [];
    const input = JSON.parse(data);
    if (!Array.isArray(input)) return [];
    const seen = new Set<string>();
    return input.slice(0,80).filter(row=>{
      if (!row || !webAddress(row.url) || seen.has(row.url) || !Number.isSafeInteger(row.time) || !sample({...row,playing:true})) return false;
      seen.add(row.url); return true;
    }).map(({url,position,duration,time})=>({url,position,duration,time}));
  } catch { return []; }
}
function clock(n:number) {
  return [Math.floor(n/3600),Math.floor(n/60)%60,Math.floor(n)%60].slice(n<3600?1:0).map(x=>String(x).padStart(2,'0')).join(':');
}
export function useWatch(state:Snapshot, active:Tab|undefined, key:string, notify:(text:string)=>void) {
  const [items, update] = useState(load);
  const [enabled,toggle] = useState(()=>{ try {return localStorage.getItem(preference)!=='off';} catch { return false; } });
  const [writeError,setError] = useState(false);
  const [resume, request] = useState<(Watch & {tabId:string;from:string;until:number})|null>(null);
  const revision = useRef(0);
  const ready = !!state.activeId && state.platform !== 'preview';
  const history = useMemo(()=>new Map(state.history.map(row=>[row.url,row.title])),[state.historyRevision,state.platform,ready]);
  // Keep progress only for URLs in the native ordinary history, including after a restart.
  const rows = useMemo(()=>items.filter(row=>history.has(row.url)),[items,history]);
  useLayoutEffect(()=>{
    if (!ready) return;
    if (items.length!==rows.length) { revision.current++; update(rows); }
    try {
      if (!rows.length) localStorage.removeItem(storageKey);
      else localStorage.setItem(storageKey,JSON.stringify(rows));
      setError(false);
    } catch { try { localStorage.removeItem(storageKey); } catch { /* disabled storage */ } setError(true); }
  },[items,rows,ready]);
  const allowed = ready && active && !active.isPrivate && !!key && !active.loading && !!webAddress(active.url);
  const tracked = !!active && history.has(active.url);
  const muted = useRef(new Set<string>());
  // Muting lasts for this visit; a removed row cannot reappear due to an in-flight sample.
  const visit = active ? JSON.stringify([active.id,active.documentRevision,active.url]) : '';
  useLayoutEffect(()=>{
    for (const k of muted.current) if (!state.tabs.some(t=>k===JSON.stringify([t.id,t.documentRevision,t.url]))) muted.current.delete(k);
  },[visit]);
  const busy = useRef(false);
  useLayoutEffect(()=>{
    if (!resume) return;
    if (!active || active.isPrivate || active.id!==resume.tabId || !history.has(resume.url) || active.error ||
        (active.url!==resume.url && key!==resume.from && !active.loading)) { request(null); return; }
    const timeout = setTimeout(()=>{request(null);notify('未找到时长匹配且可跳转的视频，请在网页中播放后重试。');},Math.max(0,resume.until-Date.now()));
    return ()=>clearTimeout(timeout);
  },[key,resume,history,active?.id,active?.loading,active?.error,notify]);
  useLayoutEffect(()=>{
    if (!allowed || !active || !tracked || !enabled || muted.current.has(visit) || (resume && resume.url!==active.url)) return;
    let alive=true, timer:ReturnType<typeof setTimeout>, played=false;
    const binding = pageBinding(state,active), url=active.url;
    const tick=async()=>{
      if (!alive) return;
      if (busy.current || document.hidden) { timer=setTimeout(tick,1200); return; }
      busy.current=true;
      const stamp = revision.current;
      try {
        const value=await bridge.invoke('videoControl',resume ? {...binding,command:'seek',seconds:resume.position,duration:resume.duration} : {...binding,command:'sample'});
        if (!alive || stamp!==revision.current || !sample(value) || muted.current.has(visit)) return;
        if (resume) {
          if (Math.abs(value.position-resume.position)<2 && Math.abs(value.duration-resume.duration)<=1.5) {
            request(null);notify(`已定位到 ${clock(value.position)}，如未播放请点网页播放键。`);
          }
          return;
        }
        if (value.duration<15 || value.position<3 || (!played && !value.playing)) return;
        played=value.playing;
        update(old=>{
          const rest=old.filter(row=>row.url!==url);
          if (value.duration-value.position<=2) return rest.length===old.length?old:rest;
          const row={url,position:Math.floor(value.position),duration:value.duration,time:Date.now()};
          if (old[0]?.url===url && old[0].position===row.position && old[0].duration===row.duration) return old;
          return [row,...rest].slice(0,80);
        });
      } catch { /* Backgrounded, navigated or no eligible document. */ }
      finally { busy.current=false; if (alive) timer=setTimeout(tick,resume?750:3500); }
    };
    timer=setTimeout(tick,resume?100:800);
    return ()=>{alive=false;clearTimeout(timer);};
  },[allowed,key,tracked,enabled,resume,visit,notify]);
  const forget=(url?:string)=>{
    revision.current++; request(null);
    for (const t of state.tabs) if (!t.isPrivate && (!url || t.url===url)) muted.current.add(JSON.stringify([t.id,t.documentRevision,t.url]));
    update(old=>url?old.filter(x=>x.url!==url):[]);
  };
  const settings=(on:boolean)=>{
    try {localStorage.setItem(preference,on?'on':'off');} catch {notify('无法保存观看偏好');return;}
    if (!on) forget(); else muted.current.clear();
    toggle(on);
  };
  return {rows,history,enabled,settings,forget,writeError,continueAt:(row:Watch)=>{
    if (!active || active.isPrivate || !history.has(row.url)) return;
    revision.current++; muted.current.delete(visit);
    request({...row,tabId:active.id,from:key,until:Date.now()+30000});
  }};
}

export function WatchPanel({watch,open}:{watch:ReturnType<typeof useWatch>;open:(row:Watch)=>void}) {
  const [confirm,setConfirm]=useState<'off'|'clear'|null>(null);
  const [expanded,expand] = useState(false);
  useEffect(()=>{if(!expanded)setConfirm(null);},[expanded]);
  return <section className="watch" data-testid="watch-panel">
    <button className="watch-open" aria-expanded={expanded} data-testid="watch-open" onClick={()=>expand(!expanded)}>
      <Clapperboard size={18}/> 继续观看 <span>{watch.enabled?`${watch.rows.length} 条`:'已关闭'}</span><b>{expanded?'收起':'展开'}</b>
    </button>
    {expanded && <div className="watch-details">
      <p>仅记住普通网页内的主视频进度，最多 80 条，跟随浏览足迹删除。点击记录会定位到上次进度，不强制播放。</p>
      <div className="watch-buttons">
        <button className="subtle" onClick={()=>watch.enabled?setConfirm('off'):watch.settings(true)}>{watch.enabled?'关闭记录':'开启记录'}</button>
        {!!watch.rows.length && <button className="subtle" onClick={()=>setConfirm('clear')}>清空观看记录</button>}
      </div>
      {confirm && <div className="watch-buttons" role="alert">{confirm==='off'?'关闭并清空全部进度？':'清空全部进度？'}
        <button className="subtle" onClick={()=>setConfirm(null)}>取消</button><button className="primary" onClick={()=>{confirm==='off'?watch.settings(false):watch.forget();setConfirm(null);}}>确认</button></div>}
      {watch.writeError && <p role="alert">无法写入本机，重启后记录可能丢失。</p>}
      {watch.enabled && !watch.rows.length && <p>暂无可续播视频。播放至少 15 秒长的点播视频后，进度会显示在这里。</p>}
      {watch.rows.map(row=><div className="watch-row" key={row.url}>
        <button data-testid="watch-resume" title={row.url} onClick={()=>open(row)}><Play size={17}/>
          <span><strong dir="auto">{watch.history.get(row.url)||new URL(row.url).hostname}</strong>
          <small>{new URL(row.url).hostname} · {clock(row.position)} / {clock(row.duration)}</small><progress value={row.position} max={row.duration}/></span>
        </button><button className="icon-btn" data-testid="watch-forget" aria-label="移除该视频进度" onClick={()=>watch.forget(row.url)}><Trash2 size={16}/></button>
      </div>)}
    </div>}
  </section>;
}
