import { useEffect, useLayoutEffect, useRef, useState, type CSSProperties } from 'react';
import { PanelLeftClose, PanelLeftOpen } from 'lucide-react';
import { bridge } from './bridge';
import type { Snapshot, Tab } from './types';
import './appearance.css';

const key = 'mica.sidebar.v1';
const clamp = (n: number) => Math.min(368, Math.max(214, Math.round(n)));
const defaults = {width:244, collapsed:false};
function readSidebar() {
  try {
    const stored = JSON.parse(localStorage.getItem(key) ?? 'null');
    if (Number.isFinite(stored?.width)) return {width:clamp(stored.width), collapsed:stored.collapsed === true};
  } catch { /* use the original layout */ }
  return defaults;
}
export function useSidebar() {
  const [layout,setLayout] = useState(readSidebar);
  const [available, setAvailable] = useState(() => window.innerWidth);
  useLayoutEffect(() => {
    const update = () => setAvailable(window.innerWidth);
    window.addEventListener('resize',update);
    return () => window.removeEventListener('resize',update);
  },[]);
  const maximum = clamp(available-640);
  const [resizing, setResizing] = useState(false);
  useEffect(() => {
    if (!resizing) try { localStorage.setItem(key,JSON.stringify(layout)); } catch { /* in memory */ }
  },[layout,resizing]);
  useEffect(() => {
    if (!resizing) return;
    const stop = () => setResizing(false);
    window.addEventListener('blur',stop);
    window.addEventListener('resize',stop);
    return () => { window.removeEventListener('blur',stop); window.removeEventListener('resize',stop); };
  },[resizing]);
  return {
    ...layout, width:Math.min(layout.width, maximum), maximum, resizing, setResizing,
    style: { '--sidebar-size':`${layout.width}px` } as CSSProperties,
    resize: (width:number) => setLayout({width:Math.min(clamp(width),maximum), collapsed:false}),
    toggle: () => setLayout(old=>({...old,collapsed:!old.collapsed})),
  };
}
type Layout = {sidebar:ReturnType<typeof useSidebar>};
export function SidebarToggle({sidebar}:Layout) {
  const title = sidebar.collapsed ? '展开侧栏' : '收起侧栏';
  return <button type="button" data-testid="sidebar-toggle" className="icon-btn sidebar-toggle" title={title}
    aria-label={title} aria-expanded={!sidebar.collapsed} onClick={sidebar.toggle}>
    {sidebar.collapsed ? <PanelLeftOpen size={18}/> : <PanelLeftClose size={18}/>}
  </button>;
}
export function SidebarWidth({sidebar}:Layout) {
  const start = useRef(0);
  return <div className="sidebar-resize" role="separator" aria-label="调整侧栏宽度" aria-orientation="vertical"
    data-testid="sidebar-width" tabIndex={0} aria-valuenow={sidebar.width} aria-valuemin={214} aria-valuemax={sidebar.maximum}
    title="拖动调整宽度，双击复原" onDoubleClick={()=>sidebar.resize(defaults.width)}
    onPointerCancel={()=>sidebar.setResizing(false)} onPointerUp={()=>sidebar.setResizing(false)}
    onPointerDown={event=>{
      if (event.button !== 0 || !event.isPrimary) return;
      event.preventDefault(); start.current = sidebar.width - event.clientX;
      event.currentTarget.setPointerCapture(event.pointerId); sidebar.setResizing(true);
    }}
    onPointerMove={event=>{
      if (sidebar.resizing && event.currentTarget.hasPointerCapture(event.pointerId)) sidebar.resize(start.current + event.clientX);
    }} onLostPointerCapture={()=>sidebar.setResizing(false)}
    onKeyDown={event=>{
      if (event.key === 'ArrowLeft' || event.key === 'ArrowRight') sidebar.resize(sidebar.width+(event.key==='ArrowRight'?8:-8));
      else if (event.key === 'Enter') sidebar.resize(defaults.width);
      else if (event.key === 'Home' || event.key === 'End') sidebar.resize(event.key==='Home'?214:368);
      else return;
      event.preventDefault();
    }}/>;
}

export function usePageBars(state: Snapshot, tab: Tab | undefined, documentKey: string, overlay: string, finding: boolean) {
  const [compact,setCompact] = useState('');
  const [full,setFull] = useState('');
  const allowed = state.platform === 'android' && !!documentKey && !!tab && !tab.isPrivate;
  useLayoutEffect(() => {
    if (!allowed || !tab) { setFull(''); setCompact(''); return; }
    return bridge.onEvent(event => {
      if ((event.type !== 'bars' && event.type !== 'immersive') || event.tabId !== tab.id ||
          event.documentRevision !== tab.documentRevision || event.viewportRevision !== state.viewportRevision) return;
      if (event.type === 'immersive') { setFull(event.enabled ? documentKey : ''); setCompact(''); }
      else setCompact(event.hidden ? documentKey : '');
    });
  },[allowed,tab,documentKey,state.viewportRevision]);
  useLayoutEffect(() => { setCompact(''); setFull(''); }, [documentKey]);
  useLayoutEffect(() => { if (overlay || finding || state.settings.autoHide === false) setCompact(''); },[overlay,finding,state.settings.autoHide]);
  if (!allowed || overlay || finding) return '';
  if (full === documentKey) return ' immersive-page';
  return compact === documentKey && state.settings.autoHide !== false ? ' compact-bars' : '';
}
export function MobileSettings({state,invoke}:{state:Snapshot;invoke:(action:string,payload:Record<string,unknown>)=>Promise<unknown>}) {
  if (state.platform !== 'android') return null;
  return <>{([
    ['autoHide', '滚动时收起底栏', '普通网页向下滚动后收起，上滑或回到顶部展开。',state.settings.autoHide !== false,'mobile-autohide'],
    ['edgeSwipe','边缘滑动前进或后退','从网页左缘向右滑返回，右缘向左滑前进。若与系统手势冲突请关闭。',!!state.settings.edgeSwipe,'mobile-edgeswipe'],
  ] as const).map(([key,title,hint,on,settingId]) => <div className="setting-row" data-setting-id={settingId} key={key}>
    <div><strong>{title}</strong><p>{hint}</p></div>
    <button type="button" role="switch" aria-label={title} aria-checked={on} className={`toggle ${on?'on':''}`}
      onClick={()=>void invoke('settings',{[key]:!on})}><i /></button>
  </div>)}</>;
}
