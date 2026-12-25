import { useState } from "react";
import { Check, RefreshCw, ShieldCheck, VenetianMask } from "lucide-react";
import type { Snapshot } from "./types";

interface Props {
  state: Snapshot;
  host: string;
  openPrivate: () => Promise<void>;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
  back: () => void;
}
const lines = (value: string) => value.split(/\r?\n/).map(line => line.trim()).filter(Boolean);

export default function PrivacyPanel({ state, host, openPrivate, invoke, back }: Props) {
  const active = state.tabs.find(t => t.id === state.activeId);
  const count = state.tabs.filter(t => t.isPrivate).length;
  const ad = state.adBlock;
  const [custom, setCustom] = useState(ad.custom.join("\n"));
  const [allow, setAllow] = useState(ad.allow.join("\n"));
  const [saving, setSaving] = useState(false);
  const [message, setMessage] = useState("");
  const [closing, setClosing] = useState(false);
  const preview = state.platform === "preview";
  const isPrivate = !!active?.isPrivate;
  const disabled = saving || isPrivate || preview;
  const siteAllowed = ad.allow.includes(host);
  const paused = siteAllowed || active?.pausedHost === host;
  const canAllow = !!host && host.includes(".") && !/^[\d.]+$/.test(host) && !host.includes(":");
  const dirty = custom !== ad.custom.join("\n") || allow !== ad.allow.join("\n");
  const save = async (update: Partial<Snapshot["adBlock"]>) => {
    setSaving(true); setMessage("");
    try {
      const result = await invoke("setAdBlock", { ...ad, ...update, tabId: state.activeId }) as Snapshot["adBlock"] | undefined;
      if (result) {
        setCustom(result.custom.join("\n")); setAllow(result.allow.join("\n"));
        setMessage("已保存。刷新已打开的网页可应用新规则。");
      }
    } finally { setSaving(false); }
  };
  const reload = async () => {
    if (await invoke("reload", { tabId: state.activeId }) !== undefined) back();
  };
  const toggleSite = async () => {
    if (isPrivate) {
      setMessage("");
      if (await invoke("pausePrivateSite", { tabId: state.activeId, host, paused: !paused }) === undefined) return;
      setMessage("只对这个无痕标签生效。刷新网页后查看效果。");
    } else await save({ allow: siteAllowed ? ad.allow.filter(x => x !== host) : [...ad.allow, host] });
  };
  return (
    <div className="privacy-panel" data-testid="privacy-panel">
      <section className="privacy-card privacy-site-card" data-testid="privacy-site-card">
        <h2><ShieldCheck size={20} />仅此站点{host && <span className="privacy-count">本页拦截 {active?.blockedCount ?? 0} 次</span>}</h2>
        {host ? <>
          <div className="privacy-site-row">
            <div>
              <strong className="privacy-site" dir="ltr">{host}</strong>
              <p>{!canAllow ? "网站例外仅支持域名" : siteAllowed ? "已在普通模式的白名单中" : paused ? "仅在此标签临时放行" : ad.enabled ? "此网站正在使用过滤规则" : "全局过滤已关闭"}</p>
            </div>
            {canAllow && !(isPrivate && siteAllowed) && <button className="subtle" data-testid="allow-site" disabled={saving || dirty || !ad.enabled} onClick={() => void toggleSite()}>{paused ? "恢复拦截" : isPrivate ? "临时放行" : "加入白名单"}</button>}
          </div>
          <p className="privacy-hint">只影响这个域名；其他网站仍按下方全局规则过滤。{isPrivate ? "无痕页不保存规则，临时放行只在当前无痕标签生效。" : ""}</p>
          <div className="privacy-actions"><button className="subtle" data-testid="privacy-reload" disabled={dirty || saving} onClick={() => void reload()}><RefreshCw size={15} />刷新并返回网页</button></div>
        </> : <p className="privacy-hint">打开一个网页后，可以在这里查看本页拦截次数，并单独放行或恢复拦截。</p>}
      </section>
      <section className="privacy-card" data-testid="privacy-global-card">
        <h2><ShieldCheck size={20} />全局规则<span className="privacy-count">内置 {ad.builtIn} 条域名规则</span></h2>
        <div className="setting-row">
          <div><strong>{ad.enabled ? "已开启广告拦截" : "已关闭广告拦截"}</strong>
            <p>仅过滤网页子资源，不阻止直接访问。内置规则由 EasyList、EasyPrivacy、EasyList China 开源列表提取并保留核心广告域名；内嵌广告和部分缓存请求可能不受影响。</p></div>
          <button role="switch" className={`toggle ${ad.enabled ? "on" : ""}`} aria-checked={ad.enabled} aria-label="启用广告拦截" disabled={disabled || dirty} onClick={() => void save({ enabled: !ad.enabled })}><i /></button>
        </div>
        {isPrivate ? <p className="privacy-hint">无痕页不保存规则。请切换到普通标签页编辑白名单或自定义拦截。</p> : <div className="privacy-editor">
          <div className="privacy-inputs">
            <label>自定义拦截<small>同时拦截该域名和它的子域名</small>
              <textarea aria-label="自定义拦截" spellCheck={false} disabled={disabled} value={custom} placeholder="ads.example.com" onChange={e => { setCustom(e.target.value); setMessage(""); }} />
            </label>
            <label>网站白名单<small>仅放行地址栏中与规则完全一致的主机</small>
              <textarea aria-label="网站白名单" spellCheck={false} disabled={disabled} value={allow} placeholder="news.example.com" onChange={e => { setAllow(e.target.value); setMessage(""); }} />
            </label>
          </div>
          <p className="privacy-hint">每行填写一个英文域名或 Punycode，每栏最多 256 条。不含协议、路径、端口或通配符。</p>
          <div className="privacy-actions">
            <button className="primary" disabled={disabled || !dirty} onClick={() => void save({ custom: lines(custom), allow: lines(allow) })}><Check size={16} />保存规则</button>
            {dirty && <button className="subtle" disabled={saving} onClick={() => { setCustom(ad.custom.join("\n")); setAllow(ad.allow.join("\n")); }}>撤销编辑</button>}
          </div>
        </div>}
        {message && <p className="privacy-hint" role="status">{message}</p>}
      </section>
      <section className="privacy-card privacy-private-card" data-testid="privacy-private-card">
        <h2><VenetianMask size={21} />无痕浏览</h2>
        <p>无痕页共享独立的登录状态，不写入历史和重启列表。关闭最后一页时清理网站数据。网站和网络服务商仍可能看到你的访问。</p>
        {preview ? <p className="privacy-hint">这是界面预览，浏览隔离和请求过滤需要原生应用。</p>
          : !state.privateAvailable ? <p className="privacy-hint" role="status">当前系统 WebView 无法隔离数据，请更新 Android System WebView 后重试。</p>
          : state.settings.webDebugging ? <p className="privacy-hint">请先在设置中关闭 WebView 调试。</p>
          : state.platform === "android" && <p className="privacy-hint">Android 临时数据可能写入磁盘，清理可能延迟到下次启动。</p>}
        <div className="privacy-actions">
          <button className="primary private-action" data-testid="privacy-start" disabled={!state.privateAvailable || state.settings.webDebugging} onClick={() => void openPrivate()}><VenetianMask size={16} />新建无痕页</button>
          {count > 0 && (!closing ? <button className="subtle" data-testid="privacy-end-prompt" onClick={() => setClosing(true)}>关闭全部无痕页（{count}）</button> : <>
            <button className="subtle" onClick={() => setClosing(false)}>取消</button>
            <button className="primary" data-testid="privacy-end" onClick={async () => { if (await invoke("closePrivateTabs", { tabId: state.activeId }) !== undefined) back(); }}>确认关闭 {count} 页</button>
          </>)}
        </div>
      </section>
    </div>
  );
}
