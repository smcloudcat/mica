import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ButtonHTMLAttributes,
  type ReactNode,
} from "react";
import {
  ArrowDown,
  ArrowDownToLine,
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  BookOpen,
  Check,
  ChevronDown,
  ChevronRight,
  CircleHelp,
  Clock3,
  Code2,
  Cloud,
  Copy,
  Download as DownloadIcon,
  Ellipsis,
  ExternalLink,
  FolderOpen,
  Globe2,
  History,
  KeyRound,
  Home,
  LayoutGrid,
  Link2,
  LoaderCircle,
  LockKeyhole,
  Maximize2,
  Menu,
  Minus,
  Moon,
  MoreHorizontal,
  Pause,
  Play,
  Plus,
  Puzzle,
  RefreshCw,
  Search,
  Settings2,
  Shield,
  ShieldCheck,
  ShieldOff,
  VenetianMask,
  SlidersHorizontal,
  Sparkles,
  Star,
  Sun,
  Trash2,
  Wifi,
  X,
  Zap,
} from "lucide-react";
import { bridge, isPreview, previewPlatform } from "./bridge";
import UserScriptsPanel from "./UserScriptsPanel";
import PrivacyPanel from "./PrivacyPanel";
import AddressBar from "./AddressBar";
import { MoreMenu, type MoreMenuItem } from "./MoreMenu";
import { AndroidDrawer, PanelHeader, useMediaQuery, ANDROID_WIDE_QUERY } from "./AndroidShell";
import LibraryPanel from "./LibraryPanel";
import CredentialsPanel from "./CredentialsPanel";
import BackupSettings from "./BackupSettings";
import { TabSidebar, TabOverview } from "./TabWorkspace";
import { FindBar, PageTools, pageBinding, pageKey } from "./PageTools";
import { StartPage } from './StartPage';
import { WatchPanel, useWatch } from './WatchPanel';
import { useSiteIcons } from './icons';
import { SidebarToggle, SidebarWidth, useSidebar, usePageBars, MobileSettings } from './Appearance';
import type { Snapshot } from "./types";

type Panel =
  "tabs" | "tools" | "downloads" | "proxy" | "bookmarks" | "history" | "credentials" | "scripts" | "privacy" | "settings" | null;
const initial: Snapshot = {
  platform: isPreview ? previewPlatform : window.MicaAndroid ? "android" : "windows",
  version: "0.7.2",
  bookmarkRevision: 0,
  historyRevision: 0,
  searchQueryRevision: 0,
  credentialRevision: 0,
  credentialsLocked: false,
  privateAvailable: false,
  adBlock: { enabled: true, custom: [], allow: [], builtIn: 0 },
  tabs: [],
  activeId: "",
  bookmarks: [],
  history: [],
  searchQueries: [],
  credentials: [],
  downloads: [],
  profiles: [],
  scripts: [],
  proxy: { enabled: false, status: "未连接", coreAvailable: false },
  settings: {
    theme: "system",
    connections: 8,
    searchEngine: "bing",
    restoreSession: true,
    developerMode: false,
    webDebugging: false,
  },
};
function normalizeSnapshot(snapshot: Snapshot): Snapshot {
  return {
    ...snapshot,
    adBlock: snapshot.adBlock ?? initial.adBlock,
    privateAvailable: snapshot.privateAvailable === true,
    searchQueries: Array.isArray(snapshot.searchQueries) ? snapshot.searchQueries : [],
    searchQueryRevision: snapshot.searchQueryRevision ?? 0,
    credentials: Array.isArray(snapshot.credentials) ? snapshot.credentials : [],
    credentialRevision: snapshot.credentialRevision ?? 0,
    credentialsLocked: snapshot.credentialsLocked === true,
    scripts: Array.isArray(snapshot.scripts) ? snapshot.scripts : [],
    settings: { ...initial.settings, ...snapshot.settings },
  };
}
const bytes = (n: number) =>
  n < 1024
    ? `${n} B`
    : n < 1048576
      ? `${(n / 1024).toFixed(1)} KB`
      : n < 1073741824
        ? `${(n / 1048576).toFixed(1)} MB`
        : `${(n / 1073741824).toFixed(2)} GB`;
const date = (time: number) =>
  new Date(time).toLocaleString("zh-CN", {
    month: "short",
    day: "numeric",
    hour: "2-digit",
    minute: "2-digit",
  });
const DOWNLOAD_LIMITS = [0, 128, 256, 512, 1024, 2048, 4096, 8192, 16384];
const limitLabel = (kib: number) =>
  kib === 0 ? "不限速" : kib >= 1024 ? `${kib / 1024} MB/s` : `${kib} KB/s`;
function templateProblem(value: string) {
  const template = value.trim();
  if (!template) return "请填写搜索模板，例如 https://example.com/search?q=%s";
  if (template.length > 2048) return "搜索模板过长";
  if (/[\u0000-\u001f\u007f]/.test(template)) return "搜索模板包含无效字符";
  if (template.split("%s").length !== 2)
    return "搜索模板必须包含且仅包含一个 %s 占位符";
  try {
    const first = new URL(template.replace("%s", "mica"));
    const second = new URL(template.replace("%s", "mica-test"));
    if (
      !["http:", "https:"].includes(first.protocol) ||
      !first.hostname ||
      first.username ||
      first.password ||
      first.origin !== second.origin
    )
      return "只允许不含用户名密码的 HTTP／HTTPS 地址，且 %s 不能位于域名中";
  } catch {
    return "搜索模板不是有效的网址";
  }
  return "";
}
function SleepSettings({
  state,
  invoke,
}: {
  state: Snapshot;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
}) {
  const saved = (state.settings.sleepAllow ?? []).join("\n");
  const [draft, setDraft] = useState(saved);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  useEffect(() => { setDraft(saved); }, [saved]);
  const enabled = state.settings.autoSleep === true;
  const minutes = state.settings.autoSleepMinutes ?? 30;
  const dirty = draft.trim() !== saved.trim();
  async function saveAllow() {
    if (busy) return;
    setBusy(true);
    setMessage("");
    try {
      const lines = draft.split(/\r?\n/).map((line) => line.trim()).filter(Boolean);
      const result = await invoke("settings", { sleepAllow: lines });
      if (result !== undefined) {
        setDraft(lines.join("\n"));
        setMessage("已保存不休眠网站。");
      }
    } finally { setBusy(false); }
  }
  return (
    <div className="setting-row sleep-settings">
      <div>
        <strong>自动休眠后台标签页</strong>
        <p>离开后超过设定时间且未在播放声音、无表单或输入框时自动释放内存；固定标签始终不休眠。</p>
        <details className="sleep-allow">
          <summary>不休眠网站（{state.settings.sleepAllow?.length ?? 0}）</summary>
          <textarea aria-label="不休眠网站" data-testid="sleep-allow" rows={3} value={draft} disabled={busy}
            onChange={(event) => { setDraft(event.target.value); setMessage(""); }}
            placeholder="每行一个域名，例如 mail.example.com" />
          <button type="button" className="subtle" data-testid="sleep-allow-save" disabled={busy || !dirty}
            onClick={() => void saveAllow()}>保存白名单</button>
          {message && <p role="status">{message}</p>}
        </details>
      </div>
      <div className="sleep-controls">
        <select aria-label="自动休眠时间" data-testid="auto-sleep-minutes" value={minutes}
          onChange={(event) => void invoke("settings", { autoSleepMinutes: Number(event.target.value) })}>
          {[5, 15, 30, 60].map((n) => <option value={n} key={n}>{n} 分钟</option>)}
        </select>
        <button role="switch" aria-checked={enabled} aria-label="自动休眠后台标签页" data-testid="auto-sleep-toggle"
          className={`toggle ${enabled ? "on" : ""}`} onClick={() => void invoke("settings", { autoSleep: !enabled })}><i /></button>
      </div>
    </div>
  );
}
function DnsSettings({
  state,
  invoke,
}: {
  state: Snapshot;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
}) {
  const saved = state.settings.dns ?? "";
  const [draft, setDraft] = useState(saved);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [failed, setFailed] = useState(false);
  useEffect(() => { setDraft(saved); }, [saved]);
  const dirty = draft.trim() !== saved;
  const presets = [
    { label: "系统默认", value: "" },
    { label: "阿里加密 DNS", value: "https://dns.alidns.com/dns-query" },
    { label: "腾讯加密 DNS", value: "https://doh.pub/dns-query" },
    { label: "阿里 IP", value: "223.5.5.5" },
    { label: "Cloudflare 加密", value: "https://cloudflare-dns.com/dns-query" },
  ];
  async function save(value: string) {
    if (busy) return;
    setBusy(true); setMessage(""); setFailed(false);
    try {
      await invoke("settings", { dns: value.trim() });
      setMessage(value.trim()
        ? "自定义 DNS 已启用（解析已实测通过）。"
        : "已恢复系统 DNS。");
    } catch (error) {
      setFailed(true);
      setMessage(error instanceof Error ? error.message : "自定义 DNS 无法启用，原网络未改变");
    } finally { setBusy(false); }
  }
  return (
    <div className="setting-row dns-setting-row">
      <div>
        <strong>自定义 DNS</strong>
        <p>填写 1–3 个公网 IP 或加密 DNS 地址（https://...，逗号分隔），留空用系统 DNS。启用前会实测解析，不通则不切换并自动恢复原网络；部分网络限制 53 端口或直连不到 Cloudflare，推荐优先用加密 DNS。</p>
        {message && <p role={failed ? "alert" : "status"} className={failed ? "dns-message-error" : "dns-message-ok"}>{message}</p>}
      </div>
      <div className="dns-controls">
        <input type="text" aria-label="自定义 DNS" data-testid="dns-input" maxLength={500} autoComplete="off"
          spellCheck={false} placeholder="如 https://dns.alidns.com/dns-query 或 223.5.5.5" value={draft} disabled={busy}
          onChange={(event) => { setDraft(event.target.value); setMessage(""); setFailed(false); }} />
        <button type="button" className="subtle" data-testid="dns-save" disabled={busy || !dirty}
          onClick={() => void save(draft)}>{busy ? "测试中…" : "应用"}</button>
        <div className="dns-presets">
          {presets.map((preset) => (
            <button key={preset.label} type="button" className="subtle" disabled={busy || preset.value === saved}
              onClick={() => { setDraft(preset.value); void save(preset.value); }}>{preset.label}</button>
          ))}
        </div>
      </div>
    </div>
  );
}
function SpeedChart({ samples }: { samples?: number[] }) {
  const points = (samples ?? []).slice(-40);
  if (points.length < 2) return null;
  const max = Math.max(1, ...points);
  const coords = points.map((value, index) => {
    const x = (index / (points.length - 1)) * 120;
    const y = 27 - (Math.max(0, value) / max) * 24;
    return `${x.toFixed(1)},${y.toFixed(1)}`;
  });
  return (
    <svg
      className="download-chart"
      viewBox="0 0 120 28"
      preserveAspectRatio="none"
      role="img"
      aria-label={`最近 ${(points.length * 0.5).toFixed(1)} 秒速度曲线，峰值 ${bytes(max)}/s`}
    >
      <polygon points={`0,28 ${coords.join(" ")} 120,28`} />
      <polyline points={coords.join(" ")} />
    </svg>
  );
}
function SearchSettings({
  state,
  invoke,
}: {
  state: Snapshot;
  invoke: (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
}) {
  const saved = state.settings.searchTemplate ?? "";
  const [draft, setDraft] = useState(saved);
  const [wantCustom, setWantCustom] = useState(false);
  const [problem, setProblem] = useState("");
  const input = useRef<HTMLInputElement>(null);
  const active = state.settings.searchEngine === "custom";
  const custom = active || wantCustom;
  const dirty = draft.trim() !== saved.trim();
  useEffect(() => {
    setDraft(saved);
  }, [saved]);
  async function choose(engine: string) {
    setProblem("");
    if (engine === "custom") {
      if (!saved) {
        setWantCustom(true);
        requestAnimationFrame(() => input.current?.focus());
        return;
      }
      setWantCustom(true);
      const result = await invoke("settings", { searchEngine: "custom" });
      if (result === undefined && !active) setWantCustom(false);
      return;
    }
    setWantCustom(false);
    await invoke("settings", { searchEngine: engine });
  }
  async function saveTemplate() {
    const error = templateProblem(draft);
    if (error) {
      setProblem(error);
      input.current?.focus();
      return;
    }
    setProblem("");
    const template = draft.trim();
    const result = await invoke(
      "settings",
      active
        ? { searchTemplate: template }
        : { searchEngine: "custom", searchTemplate: template },
    );
    if (result !== undefined) {
      setWantCustom(false);
      setDraft(template);
    }
  }
  async function clearTemplate() {
    const result = await invoke(
      "settings",
      active
        ? { searchEngine: "bing", searchTemplate: "" }
        : { searchTemplate: "" },
    );
    if (result !== undefined) {
      setWantCustom(false);
      setDraft("");
      setProblem("");
    }
  }
  return (
    <>
      <div className="setting-row">
        <div>
          <strong>默认搜索引擎</strong>
          <p>从地址栏，发现更多。</p>
        </div>
        <select
          aria-label="默认搜索引擎"
          data-testid="search-engine"
          value={custom ? "custom" : state.settings.searchEngine}
          onChange={(event) => void choose(event.target.value)}
        >
          <option value="bing">Bing</option>
          <option value="duckduckgo">DuckDuckGo</option>
          <option value="custom">自定义</option>
        </select>
      </div>
      {custom && (
        <form
          className="custom-search"
          data-testid="custom-search"
          autoComplete="off"
          spellCheck={false}
          onSubmit={(event) => {
            event.preventDefault();
            void saveTemplate();
          }}
        >
          <label>
            自定义搜索模板
            <input
              ref={input}
              aria-label="自定义搜索模板"
              data-testid="search-template"
              dir="ltr"
              spellCheck={false}
              autoCapitalize="off"
              autoCorrect="off"
              inputMode="url"
              maxLength={2048}
              placeholder="https://example.com/search?q=%s"
              value={draft}
              onChange={(event) => {
                setDraft(event.target.value);
                setProblem("");
              }}
            />
          </label>
          <p>
            用 <code>%s</code> 代表搜索词，例如{" "}
            <code>https://www.google.com/search?q=%s</code>
            。只支持不含用户名密码的 HTTP／HTTPS 地址，%s 不能位于域名中。
          </p>
          {problem && (
            <p
              className="custom-search-error"
              role="alert"
              data-testid="search-template-error"
            >
              {problem}
            </p>
          )}
          {wantCustom && !saved && !problem && (
            <p className="custom-search-hint" role="status">
              填写并保存后，地址栏就会使用自定义搜索。
            </p>
          )}
          <div className="custom-search-actions">
            {saved && (
              <button
                type="button"
                className="subtle"
                data-testid="clear-search-template"
                onClick={() => void clearTemplate()}
              >
                清除模板
              </button>
            )}
            <button
              type="submit"
              className="primary"
              data-testid="save-search-template"
              disabled={active && !dirty}
            >
              {active ? (dirty ? "保存模板" : "已启用") : "保存并启用"}
            </button>
          </div>
        </form>
      )}
    </>
  );
}
function MicaMark({ small = false }: { small?: boolean }) {
  return (
    <span className={`mica-mark ${small ? "small" : ""}`}>
      <i />
      <i />
      <i />
    </span>
  );
}
function IconButton({
  children,
  label,
  onClick,
  className = "",
  disabled = false,
  testId,
  "data-testid": dataTestId,
  ...rest
}: {
  children: ReactNode;
  label: string;
  onClick?: () => void;
  className?: string;
  disabled?: boolean;
  testId?: string;
  "data-testid"?: string;
} & Omit<ButtonHTMLAttributes<HTMLButtonElement>, "children" | "className" | "disabled" | "onClick" | "title" | "type" | "aria-label">) {
  return (
    <button
      {...rest}
      type="button"
      title={label}
      aria-label={label}
      data-testid={testId ?? dataTestId}
      className={`icon-btn ${className}`}
      onClick={onClick}
      disabled={disabled}
    >
      {children}
    </button>
  );
}
function Empty({
  icon,
  title,
  description,
}: {
  icon: ReactNode;
  title: string;
  description: string;
}) {
  return (
    <div className="empty">
      <span>{icon}</span>
      <h3>{title}</h3>
      <p>{description}</p>
    </div>
  );
}
function Landscape() {
  return (
    <svg
      className="landscape"
      viewBox="0 0 1100 500"
      fill="none"
      aria-hidden="true"
    >
      <defs>
        <linearGradient
          id="sky"
          x1="550"
          y1="0"
          x2="550"
          y2="500"
          gradientUnits="userSpaceOnUse"
        >
          <stop stopColor="#e5e8f4" />
          <stop offset=".55" stopColor="#f3e9e6" />
          <stop offset="1" stopColor="#f4f3ee" />
        </linearGradient>
        <linearGradient
          id="mt1"
          x1="500"
          y1="150"
          x2="550"
          y2="500"
          gradientUnits="userSpaceOnUse"
        >
          <stop stopColor="#a7b4cc" />
          <stop offset="1" stopColor="#e1e5ee" />
        </linearGradient>
        <linearGradient
          id="mt2"
          x1="500"
          y1="270"
          x2="550"
          y2="500"
          gradientUnits="userSpaceOnUse"
        >
          <stop stopColor="#778eaa" />
          <stop offset="1" stopColor="#d9dfe7" />
        </linearGradient>
        <linearGradient
          id="fade"
          x1="550"
          y1="320"
          x2="550"
          y2="500"
          gradientUnits="userSpaceOnUse"
        >
          <stop stopColor="#f3f4f7" stopOpacity="0" />
          <stop offset="1" stopColor="#f3f4f7" />
        </linearGradient>
        <radialGradient id="sun">
          <stop stopColor="#fffaf0" />
          <stop offset="1" stopColor="#fffaf0" stopOpacity="0" />
        </radialGradient>
      </defs>
      <rect width="1100" height="500" fill="url(#sky)" />
      <circle cx="764" cy="130" r="106" fill="url(#sun)" />
      <circle cx="764" cy="130" r="24" fill="#fff8eb" opacity=".9" />
      <path
        d="M0 351 72 300 132 319 205 249 271 282 374 172 438 220 476 198 556 282 637 240 725 291 808 202 895 273 969 234 1100 318V500H0Z"
        fill="url(#mt1)"
      />
      <path
        d="m238 370 139-118 30 33 40-21 95 92 71-58 59 28 130-108 48 41 51-10 199 140V500H0V390l103-69 85 58Z"
        fill="url(#mt2)"
        opacity=".77"
      />
      <path
        d="M0 403c158-72 207 57 365 4s158-89 316-32 226-56 419 8v117H0Z"
        fill="#a1b1bd"
        opacity=".5"
      />
      <path
        d="M0 462c200-100 335 50 527-15s315-22 573-30v83H0Z"
        fill="#bfc9ca"
        opacity=".65"
      />
      <rect y="320" width="1100" height="180" fill="url(#fade)" />
    </svg>
  );
}

export default function App() {
  const [state, setState] = useState<Snapshot>(initial);
  const wideAndroid = useMediaQuery(ANDROID_WIDE_QUERY);
  const android = state.platform === "android";
  const androidWide = android && wideAndroid;
  const androidDrawer = android && !wideAndroid;
  const [panel, setPanel] = useState<Panel>(null);
  const [historyTab, setHistoryTab] = useState<'visits' | 'queries'>('visits');
  const [drawer, setDrawer] = useState(false);
  const drawerTrigger = useRef<HTMLElement | null>(null);
  const drawerClose = useRef<HTMLButtonElement>(null);
  const panelTrigger = useRef<HTMLElement | null>(null);
  const openDrawer = () => {
    drawerTrigger.current = document.activeElement as HTMLElement | null;
    addressRef.current?.blur();
    setDrawer(true);
  };
  // 跨过平板门槛（Android 900 / 桌面 821）时收起抽屉，且不把焦点还给已隐藏的触发按钮。
  useEffect(() => {
    if (!drawer || !androidWide) return;
    drawerTrigger.current = null;
    setDrawer(false);
  }, [drawer, androidWide]);
  useLayoutEffect(() => {
    if (!drawer) {
      const trigger = drawerTrigger.current;
      drawerTrigger.current = null;
      if (trigger && trigger.isConnected && trigger.offsetParent !== null) trigger.focus({ preventScroll: true });
      return;
    }
    drawerClose.current?.focus();
    const desktop = window.matchMedia(state.platform === 'android' ? ANDROID_WIDE_QUERY : '(min-width: 821px)');
    const close = () => {
      if (!desktop.matches) return;
      drawerTrigger.current = null;
      setDrawer(false);
    };
    desktop.addEventListener('change', close);
    return () => desktop.removeEventListener('change', close);
  }, [drawer, state.platform]);
  const [toast, setToast] = useState<{ message: string; tabId: string | null } | null>(null);
  const currentTabId = useRef("");
  const [matchesOpen, setMatchesOpen] = useState(false);
  const [moreOpen, setMoreOpen] = useState(false);
  const [findPage, setFindPage] = useState("");
  const findRef = useRef<HTMLInputElement>(null);
  const sidebar = useSidebar();
  const [startEditing, setStartEditing] = useState(false);
  const overlay = sidebar.resizing ? 'resize' : drawer && !androidWide ? 'drawer' : matchesOpen ? 'address' : moreOpen ? 'more' : panel ? 'panel' : startEditing ? 'start' : '';
  const overlayRef = useRef(overlay);
  const [search, setSearch] = useState("");
  const [busy, setBusy] = useState("");
  const [developerConfirmation, setDeveloperConfirmation] = useState<"developer" | "usb" | null>(null);
  const [systemDark, setSystemDark] = useState(() =>
    window.matchMedia("(prefers-color-scheme: dark)").matches,
  );
  const [profileName, setProfileName] = useState("我的订阅");
  const [profileUrl, setProfileUrl] = useState("");
  const [profileYaml, setProfileYaml] = useState("");
  const [downloadUrl, setDownloadUrl] = useState("");
  const [selectedDownloads, setSelectedDownloads] = useState<string[]>([]);
  const [update, setUpdate] = useState<{
    available: boolean;
    version?: string;
    url?: string;
    notes?: string;
    message?: string;
  } | null>(null);
  const viewport = useRef<HTMLDivElement>(null);
  const addressRef = useRef<HTMLInputElement>(null);
  const busyLock = useRef(false);
  const active = state.tabs.find((t) => t.id === state.activeId);
  const home = !active || active.url === "mica://newtab";
  const resolvedTheme = state.settings.theme === "system"
    ? systemDark ? "dark" : "light"
    : state.settings.theme;
  const privateMode = active?.isPrivate === true;
  const documentKey = active && !home && !active.error ? pageKey(state, active) : "";
  const finding = !!findPage && findPage === documentKey;
  const {icons, clearIcon} = useSiteIcons(state);
  const barClass = usePageBars(state, active, documentKey, overlay, finding);
  const notify = useCallback((message: string, tabId: string | null = currentTabId.current) => {
    if (tabId === null || tabId === currentTabId.current) setToast({ message, tabId });
  }, []);
  // 关闭面板后把焦点还给触发它的按钮；Android 从抽屉进入时触发按钮已卸载，回落到顶栏菜单键（平板回落到侧栏开关）。
  const restorePanelFocus = useCallback(() => {
    const trigger = panelTrigger.current;
    panelTrigger.current = null;
    requestAnimationFrame(() => {
      if (trigger && trigger.isConnected && trigger.offsetParent !== null) trigger.focus({ preventScroll: true });
      else if (android) {
        const menu = document.querySelector<HTMLElement>('[data-testid="mobile-menu"]');
        const fallback = menu && menu.offsetParent !== null ? menu : document.querySelector<HTMLElement>('[data-testid="sidebar-toggle"]');
        fallback?.focus({ preventScroll: true });
      }
    });
  }, [android]);
  const dismissPanel = useCallback(() => { setPanel(null); restorePanelFocus(); }, [restorePanelFocus]);
  // Android 全屏面板打开时把焦点送进「返回」键，读屏与键盘不会停在面板背后的界面上。
  useLayoutEffect(() => {
    if (!panel || !android) return;
    document.querySelector<HTMLElement>('[data-testid="panel-back"]')?.focus({ preventScroll: true });
  }, [panel, android]);
  const watch = useWatch(state, active, documentKey, notify);
  const openFind = useCallback(() => {
    if (!documentKey || active?.loading) {
      if (!finding) notify(home ? "请先打开网页" : "请在网页加载完成后查找");
      return;
    }
    addressRef.current?.blur();
    setDrawer(false); setPanel(null); setFindPage(documentKey);
    findRef.current?.focus(); findRef.current?.select();
  }, [documentKey, active?.loading, finding, home, notify]);
  const openFindRef = useRef(openFind);
  useLayoutEffect(() => {
    openFindRef.current = openFind;
    if (findPage && (!finding || panel)) setFindPage("");
  }, [openFind, finding, findPage, panel]);
  const hasPrivateTabs = state.tabs.some(t => t.isPrivate);
  const privateDraftId = privateMode ? state.activeId : "";
  const debugBlocked = hasPrivateTabs || !!state.privateExitPending;
  const site = (() => {
    if (!active || home) return "";
    try { return new URL(active.url).hostname.toLowerCase().replace(/\.$/, ""); } catch { return ""; }
  })();
  const filterPaused = !state.adBlock.enabled || (!!site && (active?.pausedHost === site || state.adBlock.allow.includes(site)));
  const inspectablePage = !privateMode && !home && !active?.error && /^https?:\/\//i.test(active?.url ?? "");
  const activeDownloads = state.downloads.filter(
    (d) => d.status === "downloading",
  ).length;
  const chosenDownloads = state.downloads.filter((item) =>
    selectedDownloads.includes(item.id),
  );
  const downloadLimit = state.settings.downloadLimit ?? 0;
  const invoke = useCallback(
    async (action: string, payload: Record<string, unknown> = {}) => {
      const origin = currentTabId.current;
      try {
        return await bridge.invoke(action, payload);
      } catch (error) {
        notify(error instanceof Error ? error.message : "操作未完成，请重试", origin);
        return undefined;
      }
    },
    [notify],
  );
  useEffect(() => {
    let alive = true;
    let receivedSnapshot = false;
    bridge
      .invoke("snapshot")
      .then((data) => {
        if (alive && !receivedSnapshot && data && typeof data === "object" && "tabs" in data)
          setState(normalizeSnapshot(data as Snapshot));
      })
      .catch((error) => { if (alive && !receivedSnapshot) notify(String(error)); });
    const unsubscribe = bridge.onEvent((event) => {
      if (!alive) return;
      if (event.type === "snapshot") {
        // A late initial reply must not reinstate a tab that a newer push removed.
        receivedSnapshot = true;
        setState(normalizeSnapshot(event.data));
      } else if (event.type === "ui") {
        if (event.command === "find") {
          openFindRef.current();
        } else if (event.command === "focusAddress") {
          addressRef.current?.focus();
          addressRef.current?.select();
        } else if (event.command === "backOverlay") {
          if (overlayRef.current === 'address') addressRef.current?.blur();
          else if (overlayRef.current === 'drawer') setDrawer(false);
          else if (overlayRef.current === 'more') setMoreOpen(false);
          else if (overlayRef.current === 'panel') dismissPanel();
          else setFindPage("");
        } else if (event.command === "downloads" || event.command === "scripts" || event.command === "history" || event.command === "bookmarks") {
          addressRef.current?.blur();
          setPanel(event.command);
          setDrawer(false);
        } else {
          addressRef.current?.blur();
          setPanel(null);
          setDrawer(false);
          setFindPage("");
        }
      } else if (event.type === "toast") notify(event.message, event.global ? null : currentTabId.current);
    });
    return () => {
      alive = false;
      unsubscribe();
    };
  }, [notify, dismissPanel]);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => setToast(null), 4200);
    return () => clearTimeout(t);
  }, [toast]);
  useLayoutEffect(() => { overlayRef.current = overlay; }, [overlay]);
  useLayoutEffect(() => {
    currentTabId.current = state.activeId;
    setToast(previous => previous?.tabId === null ? previous : null);
    setSearch("");
    setDownloadUrl("");
    setDeveloperConfirmation(null);
  }, [state.activeId]);
  useLayoutEffect(() => {
    // These drafts live above the panels, which can be closed during a tab switch.
    setProfileName("我的订阅");
    setProfileUrl("");
    setProfileYaml("");
  }, [privateDraftId]);
  useEffect(() => {
    const mq = window.matchMedia("(prefers-color-scheme: dark)");
    const apply = () => setSystemDark(mq.matches);
    apply();
    mq.addEventListener("change", apply);
    return () => mq.removeEventListener("change", apply);
  }, []);
  useEffect(() => {
    document.documentElement.dataset.theme = resolvedTheme;
    document.documentElement.style.colorScheme = resolvedTheme;
  }, [resolvedTheme]);
  useEffect(() => {
    setDeveloperConfirmation(null);
  }, [panel, state.settings.developerMode, state.settings.webDebugging]);
  useEffect(() => {
    // 更多菜单只属于当前页面：切页、开面板、开抽屉或开始输入地址时自动收起。
    setMoreOpen(false);
  }, [panel, state.activeId, drawer, matchesOpen]);
  useEffect(() => {
    const node = viewport.current;
    if (!node || !state.activeId) return;
    const send = () => {
      const r = node.getBoundingClientRect();
      void bridge
        .invoke("viewport", {
          x: Math.round(r.x),
          y: Math.round(r.y),
          width: Math.round(r.width),
          height: Math.round(r.height),
          tabId: state.activeId,
          viewportRevision: state.viewportRevision,
          visible: !home && !overlay && !active?.error,
          overlay: !!overlay,
          finding,
          dpr: devicePixelRatio,
        })
        .catch(() => {});
    };
    const observer = new ResizeObserver(send);
    observer.observe(node);
    send();
    window.addEventListener("resize", send);
    return () => {
      observer.disconnect();
      window.removeEventListener("resize", send);
    };
  }, [home, overlay, finding, active?.error, state.activeId, state.viewportRevision]);
  useEffect(() => {
    // Only acknowledge a committed ordinary UI. Native keeps capture protection
    // until WebView has also drawn it, and rejects acknowledgements from old tabs.
    if (state.platform !== "android" || !state.privateExitPending || !active?.id || hasPrivateTabs) return;
    const frame = requestAnimationFrame(() => {
      void bridge.invoke("normalFrameReady", {
        tabId: state.activeId, viewportRevision: state.viewportRevision,
      }).catch(() => {});
    });
    return () => cancelAnimationFrame(frame);
  }, [state.platform, state.privateExitPending, state.activeId, state.viewportRevision, hasPrivateTabs, active?.id]);
  useEffect(() => {
    const listener = (event: KeyboardEvent) => {
      if (event.isComposing || event.defaultPrevented || overlayRef.current === 'start') return;
      if (event.key === 'Escape' && overlayRef.current && !(event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement || event.target instanceof HTMLSelectElement)) {
        event.preventDefault();
        if (overlayRef.current === 'drawer') setDrawer(false);
        else if (overlayRef.current === 'more') setMoreOpen(false);
        else if (overlayRef.current === 'address') addressRef.current?.blur();
        else dismissPanel();
        return;
      }
      if (event.key === 'Escape' && finding && !overlayRef.current) {
        event.preventDefault(); setFindPage(""); return;
      }
      if (!(event.ctrlKey || event.metaKey) || event.altKey) return;
      const key = event.key.toLowerCase();
      if (key === 'f' && !event.shiftKey) {
        event.preventDefault(); openFind(); return;
      }
      if (key === 't' && event.shiftKey) {
        event.preventDefault();
        if (!event.repeat && active) void invoke('reopenTab', { tabId: active.id }).then(result => {
          if (result !== undefined) { setPanel(null); setDrawer(false); }
        });
        return;
      }
      if (active && !home && !active.error && ['+', '=', '-', '0'].includes(key)) {
        event.preventDefault();
        const zoom = key === '0' ? 100 : Math.max(50, Math.min(200, (active.zoom ?? 100) + (key === '-' ? -10 : 10)));
        void invoke('setSiteZoom', { ...pageBinding(state, active), zoom });
        return;
      }
      if (!event.altKey && ((!event.shiftKey && key === 'h') || (event.shiftKey && key === 'o'))) {
        event.preventDefault();
        addressRef.current?.blur();
        setDrawer(false); setPanel(key === 'h' ? 'history' : 'bookmarks');
        return;
      }
      if (event.key === "l") {
        event.preventDefault();
        addressRef.current?.focus();
        addressRef.current?.select();
      }
      if (event.key === "t") {
        event.preventDefault();
        void invoke("newTab").then((result) => {
          if (result !== undefined) setPanel(null);
        });
      }
      if (event.key === "w") {
        event.preventDefault();
        if (active) void invoke("closeTab", { id: active.id });
      }
      if (event.key === "j") {
        event.preventDefault();
        setPanel((p) => (p === "downloads" ? null : "downloads"));
      }
      if (event.key === "d") {
        event.preventDefault();
        if (!home && active) void invoke("bookmark", { tabId: active.id });
      }
    };
    window.addEventListener("keydown", listener);
    return () => window.removeEventListener("keydown", listener);
  }, [invoke, active, home, finding, openFind, state, dismissPanel]);
  const showTab = () => { setPanel(null); setDrawer(false); };
  const requestPrivate = () => state.privateAvailable ? void openPrivate() : openPanel('privacy');
  const openPrivate = async () => {
    if ((await invoke("newTab", { isPrivate: true })) !== undefined) {
      setPanel(null); setDrawer(false);
    }
  };
  const navigate = (value: string) => {
    if (!value.trim() || !active) return;
    setPanel(null);
    setDrawer(false);
    setSearch("");
    void invoke("navigate", { input: value, tabId: active.id });
  };
  const switchTo = async (item: import('./library').Suggestion) => {
    if (item.tabId && await invoke('switchTab', {id:item.tabId, expectedUrl:item.url, tabId:state.activeId}) !== undefined) showTab();
  };
  const newTab = async () => {
    if ((await invoke("newTab")) !== undefined) { setPanel(null); setDrawer(false); }
  };
  const openPanel = (next: Panel, tab?: 'visits' | 'queries') => {
    addressRef.current?.blur();
    if (next === 'history') setHistoryTab(tab ?? 'visits');
    const focus = typeof document !== 'undefined' ? document.activeElement : null;
    const fromSidebar = focus instanceof HTMLElement && !!focus.closest('.sidebar');
    if (panel !== next || tab) panelTrigger.current = focus instanceof HTMLElement && !(androidDrawer && fromSidebar) ? focus : null;
    setPanel((p) => (p === next && !tab ? null : next));
    setDrawer(false);
  };
  // 抽屉里的入口总是直接打开对应面板（不因重复点击而收起），并把焦点交给面板返回键。
  const openFromDrawer = (next: Exclude<Panel, null>) => {
    addressRef.current?.blur();
    if (next === 'history') setHistoryTab('visits');
    panelTrigger.current = null;
    setPanel(next);
    setDrawer(false);
  };
  const run = async (key: string, fn: () => Promise<void>) => {
    if (busyLock.current) return;
    busyLock.current = true;
    setBusy(key);
    try {
      await fn();
    } finally {
      busyLock.current = false;
      setBusy("");
    }
  };
  const toggleDownload = (id: string) =>
    setSelectedDownloads((list) =>
      list.includes(id) ? list.filter((value) => value !== id) : [...list, id],
    );
  const batchDownloads = async (
    command: "pause" | "resume" | "retry" | "removeCompleted",
  ) => {
    const eligible = chosenDownloads.filter((item) =>
      command === "pause"
        ? ["queued", "downloading"].includes(item.status)
        : command === "resume"
          ? item.status === "paused"
          : command === "retry"
            ? item.status === "failed"
            : item.status === "completed",
    );
    if (!eligible.length) {
      notify("所选任务中没有可执行该操作的项目");
      return;
    }
    const result = await invoke("downloadBatch", {
      ids: eligible.map((item) => item.id),
      command,
    });
    if (result && typeof result === "object") {
      const { changed = 0, skipped = 0 } = result as {
        changed?: number;
        skipped?: number;
      };
      notify(
        changed || skipped
          ? `已处理 ${changed} 个任务${skipped ? `，跳过 ${skipped} 个` : ""}`
          : "没有需要处理的下载任务",
      );
    }
  };
  const titles: Record<NonNullable<Panel>, string> = {
    tabs: "标签概览",
    tools: "页面工具",
    downloads: "下载中心",
    proxy: "连接与订阅",
    bookmarks: "我的收藏",
    history: "浏览足迹",
    credentials: "密码本",
    scripts: "插件与用户脚本",
    privacy: "隐私与广告拦截",
    settings: "偏好设置",
  };
  const bookmarked = state.bookmarks.some((b) => b.url === active?.url);
  const hour = new Date().getHours();
  const greeting =
    hour < 6
      ? "夜深了，慢慢探索。"
      : hour < 12
        ? "早上好，世界正好。"
        : hour < 18
          ? "午后好，留一点时间给好奇。"
          : "晚上好，让思绪自由漫游。";
  const moreItems: MoreMenuItem[] = [
    {
      id: "proxy",
      label: "连接与订阅",
      icon: <Globe2 size={17} />,
      testId: "more-proxy",
      active: state.proxy.enabled,
      onSelect: () => openPanel("proxy"),
    },
    {
      id: "downloads",
      label: "下载中心",
      icon: <ArrowDownToLine size={17} />,
      testId: "more-downloads",
      badge: activeDownloads,
      onSelect: () => openPanel("downloads"),
    },
    ...(documentKey ? [{
      id: "tools",
      label: "页面工具",
      icon: <SlidersHorizontal size={17} />,
      testId: "open-page-tools",
      onSelect: () => openPanel("tools"),
    }] : []),
    {
      id: "settings",
      label: "偏好设置",
      icon: <Settings2 size={17} />,
      testId: "more-settings",
      onSelect: () => openPanel("settings"),
    },
  ];

  const reloadButton = (testId: string) => (
    <IconButton
      key={testId}
      label={!home && active?.loading ? "停止加载" : "刷新"}
      className="reload-button"
      data-testid={testId}
      disabled={!!panel}
      onClick={() => {
        if (home) notify("新的一页，已经为你准备好了");
        else if (active) void invoke("reload", {
          tabId: active.id, expectedUrl: active.url, ...(active.loading ? { stop: true } : {}),
        });
      }}
    >
      {!home && active?.loading ? <X size={18} /> : <RefreshCw size={17} />}
    </IconButton>
  );

  return (
    <div className={`app platform-${state.platform}${androidDrawer ? " android-drawer" : ""}${androidWide ? " android-wide" : ""}${drawer ? " drawer-open" : ""}${privateMode ? " private-mode" : ""}${sidebar.collapsed && !androidDrawer ? ' sidebar-off' : ''}${sidebar.resizing?' resizing':''}${barClass}`} style={sidebar.style}>
      {drawer && !androidWide && (
        <button
          className="drawer-scrim"
          aria-label="关闭侧栏"
          onClick={() => setDrawer(false)}
        />
      )}
      <aside id="mica-sidebar" className={`sidebar${drawer && !androidWide ? " open" : ""}${androidDrawer ? " android-sidebar" : ""}`}>
        {androidDrawer ? (
          <AndroidDrawer
            state={state}
            active={active}
            privateMode={privateMode}
            home={home}
            filterPaused={filterPaused}
            blockedCount={active?.blockedCount ?? 0}
            bookmarked={bookmarked}
            documentOpen={!!documentKey}
            mark={<MicaMark />}
            closeRef={drawerClose}
            onClose={() => setDrawer(false)}
            onHome={() => { if (home) showTab(); else { setDrawer(false); navigate('mica://newtab'); } }}
            onOpen={openFromDrawer}
            onBookmark={() => {
              setDrawer(false);
              if (active && !home) void invoke(bookmarked ? 'removeBookmark' : 'bookmark', { url: active.url, tabId: state.activeId });
            }}
            onToggleTheme={() => void invoke('settings', { theme: resolvedTheme === 'dark' ? 'light' : 'dark' })}
            resolvedTheme={resolvedTheme}
          />
        ) : (<>
        <div className="brand">
          <MicaMark />
          <span>
            mica<span className="brand-dot">.</span>
          </span>
          {privateMode && <span className="sidebar-mode"><VenetianMask size={12} />无痕</span>}
          {isPreview && <span className="alpha">PREVIEW</span>}
          {drawer && <button ref={drawerClose} className="icon-btn drawer-close" aria-label="关闭菜单" onClick={() => setDrawer(false)}><X size={20} /></button>}
        </div>
        <button className="side-item drawer-home" data-testid="drawer-home" onClick={() => { if (home) showTab(); else { setDrawer(false); navigate('mica://newtab'); } }}>
          <Home size={17} /><span className="nav-label">主页</span>
        </button>
        <TabSidebar state={state} icons={icons} panelOpen={!!panel} invoke={invoke} onShowTab={showTab}
          onPrivate={requestPrivate} onOverview={() => openPanel("tabs")} />
        <div className="sidebar-bottom-group">
          <div className="sidebar-collections">
            <div className="section-label">资料</div>
            <button
              className={`side-item ${panel === "bookmarks" ? "selected" : ""}`}
              title="我的收藏"
              onClick={() => openPanel("bookmarks")}
            >
              <Star size={17} />
              <span className="nav-label">我的收藏</span>
              <span className="count">{state.bookmarks.length || ""}</span>
            </button>
            <button
              className={`side-item ${panel === "history" ? "selected" : ""}`}
              title="浏览足迹"
              onClick={() => openPanel("history")}
            >
              <History size={17} />
              <span className="nav-label">浏览足迹</span>
            </button>
            <button
              className={`side-item ${panel === "credentials" ? "selected" : ""}`}
              data-testid="open-credentials"
              aria-label="密码本"
              title="密码本"
              onClick={() => openPanel("credentials")}
            >
              <KeyRound size={17} />
              <span className="nav-label">密码本</span>
              <span className="count">{state.credentials.length || ""}</span>
            </button>
            <button
              className={`side-item ${panel === "scripts" ? "selected" : ""}`}
              data-testid="open-scripts"
              aria-label="插件与用户脚本"
              title="插件与用户脚本"
              onClick={() => openPanel("scripts")}
            >
              <Puzzle size={17} />
              <span className="nav-label">插件与用户脚本</span>
              <span className="count">{state.scripts.length || ""}</span>
            </button>
          </div>
          <div className="sidebar-bottom">
            <button
              className={panel === "downloads" ? "selected" : ""}
              title="下载"
              onClick={() => openPanel("downloads")}
            >
              <ArrowDownToLine size={18} />
              <span className="nav-label">下载</span>
              {activeDownloads > 0 && <b>{activeDownloads}</b>}
            </button>
            <button
              className={panel === "settings" ? "selected" : ""}
              title="设置"
              onClick={() => openPanel("settings")}
            >
              <Settings2 size={18} />
              <span className="nav-label">设置</span>
            </button>
            <IconButton
              label={resolvedTheme === "dark" ? "切换到日间主题" : "切换到夜间主题"}
              testId="theme-quick-toggle"
              onClick={() =>
                void invoke("settings", {
                  theme: resolvedTheme === "dark" ? "light" : "dark",
                })
              }
            >
              {resolvedTheme === "dark" ? (
                <Sun size={17} />
              ) : (
                <Moon size={17} />
              )}
            </IconButton>
          </div>
          <button
            type="button"
            className={`connection-line${state.proxy.enabled ? " connected" : ""}`}
            data-testid="sidebar-connection"
            title={state.proxy.enabled
              ? `连接与订阅 · ${state.proxy.node || "浏览器专属代理"}`
              : "连接与订阅 · 未连接"}
            onClick={() => openPanel("proxy")}
          >
            <i className={state.proxy.enabled ? "online" : ""} aria-hidden="true" />
            <span className="nav-label">
              <span className="sr-only">连接与订阅：</span>
              {state.proxy.enabled
                ? `已连接 · ${state.proxy.node || "浏览器专属代理"}`
                : "未连接 · Clash 订阅"}
            </span>
            <ChevronRight size={13} aria-hidden="true" />
          </button>
          <div className="sidebar-footnote">
            为好奇心，留一扇窗。<span>v{state.version}</span>
          </div>
        </div>
        </>)}
      </aside>
      {state.platform !== 'android' && <SidebarWidth sidebar={sidebar} />}
      <main className="main-shell" inert={drawer && !androidWide}>
        <header className="toolbar">
          {(!android || androidWide) && <SidebarToggle sidebar={sidebar} />}
          <IconButton
            label={android ? "菜单" : "标签页与菜单"}
            className="mobile-menu"
            data-testid="mobile-menu"
            aria-expanded={drawer}
            aria-controls="mica-sidebar"
            onClick={openDrawer}
          >
            <Menu size={19} />
          </IconButton>
          <div className="nav-buttons">
            <IconButton
              label="后退"
              disabled={!active?.canGoBack}
              onClick={() => void invoke("back")}
            >
              <ArrowLeft size={17} />
            </IconButton>
            <IconButton
              label="前进"
              disabled={!active?.canGoForward}
              onClick={() => void invoke("forward")}
            >
              <ArrowRight size={17} />
            </IconButton>
            {reloadButton("reload-button")}
          </div>
          <AddressBar key={state.activeId} state={state} inputRef={addressRef} onOpen={setMatchesOpen}
            onManageQueries={() => privateMode ? undefined : openPanel('history', 'queries')}
            navigate={navigate} switchTo={switchTo}
            leading={<>
              <span className="address-symbol">
                {home ? <Search size={15} /> : active?.url.startsWith('https:') ? <LockKeyhole size={14} /> : <Globe2 size={15} />}
              </span>
              {privateMode && <span className="private-badge"><VenetianMask size={14} />无痕</span>}
            </>}>
            <kbd>Ctrl L</kbd>
            <IconButton
              label={`隐私与拦截 · ${filterPaused ? "已暂停" : `本页 ${active?.blockedCount ?? 0} 次`}`}
              testId="open-privacy" className={`privacy-button${filterPaused ? " paused" : ""}`}
              onClick={() => openPanel("privacy")}
            >
              {filterPaused ? <ShieldOff size={16} /> : <ShieldCheck size={16} />}
              {!home && !!active?.blockedCount && <b>{active.blockedCount > 99 ? "99+" : active.blockedCount}</b>}
            </IconButton>
            {!privateMode && <IconButton
              label={bookmarked ? "已收藏" : "收藏此页面"}
              className="bookmark-button"
              disabled={home}
              onClick={() =>
                void invoke(bookmarked ? "removeBookmark" : "bookmark", {
                  url: active?.url, tabId: state.activeId,
                })
              }
            >
              <Star size={15} fill={bookmarked ? "currentColor" : "none"} />
            </IconButton>}
          </AddressBar>
          {/* 手机顶栏（≤600px）：菜单 → 地址 → 刷新／停止，其余入口在抽屉里。 */}
          <div className="phone-reload">{reloadButton("phone-reload")}</div>
          <div className="toolbar-actions">
            <MoreMenu open={moreOpen} onOpenChange={(next) => {
              if (next) addressRef.current?.blur();
              setMoreOpen(next);
            }} items={moreItems} />
          </div>
          {android && (
            <div
              className={`toolbar-progress${!home && active?.loading && !panel ? " active" : ""}`}
              data-testid="toolbar-progress"
              aria-hidden="true"
            />
          )}
          {state.platform === "windows" && (
            <div className="window-controls">
              <IconButton
                label="最小化"
                onClick={() => void invoke("window", { command: "minimize" })}
              >
                <Minus size={14} />
              </IconButton>
              <IconButton
                label="最大化／还原"
                onClick={() => void invoke("window", { command: "maximize" })}
              >
                <Maximize2 size={12} />
              </IconButton>
              <IconButton
                label="关闭窗口"
                className="window-close"
                onClick={() => void invoke("window", { command: "close" })}
              >
                <X size={17} />
              </IconButton>
            </div>
          )}
        </header>

        {finding && active && <FindBar key={documentKey} page={pageBinding(state, active)} inputRef={findRef}
          close={() => setFindPage("")} />}
        <div className="page-area">
          {matchesOpen && <button type="button" aria-label="收起地址栏建议" tabIndex={-1} className="address-dismiss" onClick={() => addressRef.current?.blur()} />}
          <div
            id="web-viewport"
            ref={viewport}
            className={`web-viewport ${home || panel ? "inactive" : ""}`}
          />
          {home && !panel && privateMode && (
            <div className="home-page">
              <section className="private-home" data-testid="private-home">
                <span className="private-heading"><VenetianMask size={26} /> MICA · 无痕浏览</span>
                <h1>这次浏览，不记入历史。</h1>
                <p>无痕标签共享独立的登录状态。关掉最后一个无痕页后，Mica 会清理这组网站数据，重启也不会恢复这些页面。</p>
                <form className="hero-search" onSubmit={event => { event.preventDefault(); navigate(search); }}>
                  <Search size={20} />
                  <input key={state.activeId} aria-label="无痕搜索" placeholder="搜索，或输入网址" autoComplete="off" autoCorrect="off" autoCapitalize="off" spellCheck={false} value={search} onChange={e => setSearch(e.target.value)} />
                  <button type="submit" aria-label="开始无痕搜索"><ArrowRight size={18} /></button>
                </form>
                <p>无痕页不运行用户脚本，不能添加收藏或新建下载。网站、网络服务商和输入法仍可能记录你的访问。{state.platform === "android" && "Android 临时数据可能落盘，清理可能延迟到下次启动。"}</p>
                <div className="privacy-actions">
                  <button className="subtle" onClick={() => openPanel("privacy")}><Shield size={15} />管理无痕页与拦截规则</button>
                  <button className="subtle" onClick={() => void invoke("closeTab", { id: state.activeId })}>关闭此页</button>
                </div>
              </section>
            </div>
          )}
          {home && !panel && !privateMode && active && (
            <StartPage key={active.id} state={state} search={search} setSearch={setSearch} navigate={navigate} switchTo={switchTo}
              openPanel={openPanel} invoke={invoke} greeting={greeting} landscape={<Landscape />}
              icons={icons} onEditing={setStartEditing} />
          )}
          {!home && !panel && active?.error && (
            <div className="page-error">
              <Empty
                icon={<Cloud size={35} />}
                title="这次没能抵达"
                description={active.error}
              />
              <button className="primary" onClick={() => void invoke("reload")}>
                <RefreshCw size={16} />
                重新加载
              </button>
              <button className="subtle" onClick={() => openPanel("proxy")}>
                检查连接设置
              </button>
            </div>
          )}
          {panel && (
            <div className="panel-page" data-testid="panel-page">
              <PanelHeader title={titles[panel]} android={android} onClose={dismissPanel} />
              {panel === "tabs" && <TabOverview state={state} icons={icons} invoke={invoke} onShowTab={showTab} onPrivate={requestPrivate} />}
              {panel === "tools" && active && <PageTools key={documentKey} state={state} tab={active} invoke={invoke}
                openFind={openFind} back={showTab} clearIcon={clearIcon} />}
              {panel === "privacy" && (
                <PrivacyPanel key={state.activeId} state={state} host={site} openPrivate={openPrivate} invoke={invoke} back={dismissPanel} />
              )}
              {panel === "downloads" && (
                <>
                  <div className="panel-intro">
                    <p>
                      快一点，也稳一点。Range 分段并行，不支持时自动回退单连接。
                    </p>
                    <span className="pill">
                      {state.settings.connections} 连接／任务 ·{" "}
                      {limitLabel(downloadLimit)}
                    </span>
                  </div>
                  {privateMode ? <p className="panel-description">无痕页不能新建下载，请切换到普通标签页。下方是普通下载记录。</p> : <form
                    className="input-card"
                    onSubmit={(event) => {
                      event.preventDefault();
                      void run("download", async () => {
                        const result = await invoke("download", { url: downloadUrl, tabId: state.activeId });
                        if (result !== undefined && currentTabId.current === state.activeId)
                          setDownloadUrl(current => current === downloadUrl ? "" : current);
                      });
                    }}
                  >
                    <div className="input-icon">
                      <Link2 size={19} />
                    </div>
                    <input
                      type="url"
                      required
                      placeholder="粘贴下载链接（https://…）"
                      aria-label="下载链接"
                      value={downloadUrl}
                      onChange={(event) => setDownloadUrl(event.target.value)}
                    />
                    <button className="primary" disabled={!!busy} type="submit">
                      <Plus size={16} />
                      <span>新建下载</span>
                    </button>
                  </form>}
                  <div className="section-heading">
                    <h2>
                      所有任务{" "}
                      <span>
                        {state.downloads.length.toString().padStart(2, "0")}
                      </span>
                    </h2>
                    <button onClick={() => void invoke("openFolder")}>
                      <FolderOpen size={15} />
                      下载文件夹
                    </button>
                  </div>
                  {!state.downloads.length ? (
                    <Empty
                      icon={<ArrowDownToLine size={32} />}
                      title="让值得的东西，留在身边。"
                      description="在网页中点击下载，或在上方粘贴文件链接。"
                    />
                  ) : (
                    <>
                      <div className="download-controls" data-testid="download-controls">
                        <label className="download-select-all">
                          <input
                            type="checkbox"
                            aria-label="全选下载任务"
                            checked={chosenDownloads.length === state.downloads.length}
                            ref={(element) => {
                              if (element)
                                element.indeterminate =
                                  chosenDownloads.length > 0 &&
                                  chosenDownloads.length < state.downloads.length;
                            }}
                            onChange={(event) =>
                              setSelectedDownloads(
                                event.target.checked
                                  ? state.downloads.map((item) => item.id)
                                  : [],
                              )
                            }
                          />
                          <span>
                            {chosenDownloads.length
                              ? `已选 ${chosenDownloads.length} / ${state.downloads.length}`
                              : "全选"}
                          </span>
                        </label>
                        <div className="download-batch" role="group" aria-label="批量操作">
                          <button
                            type="button"
                            className="subtle"
                            data-testid="batch-pause"
                            disabled={
                              !chosenDownloads.some((item) =>
                                ["queued", "downloading"].includes(item.status),
                              )
                            }
                            onClick={() => void batchDownloads("pause")}
                          >
                            <Pause size={14} />
                            暂停
                          </button>
                          <button
                            type="button"
                            className="subtle"
                            data-testid="batch-resume"
                            disabled={
                              !chosenDownloads.some((item) => item.status === "paused")
                            }
                            onClick={() => void batchDownloads("resume")}
                          >
                            <Play size={14} />
                            继续
                          </button>
                          <button
                            type="button"
                            className="subtle"
                            data-testid="batch-retry"
                            disabled={
                              !chosenDownloads.some((item) => item.status === "failed")
                            }
                            onClick={() => void batchDownloads("retry")}
                          >
                            <RefreshCw size={14} />
                            重试
                          </button>
                          <button
                            type="button"
                            className="subtle"
                            data-testid="batch-remove-completed"
                            disabled={
                              !chosenDownloads.some((item) => item.status === "completed")
                            }
                            onClick={() => void batchDownloads("removeCompleted")}
                          >
                            <Trash2 size={14} />
                            清理已完成
                          </button>
                        </div>
                        <label className="download-limit">
                          <span>整体限速</span>
                          <select
                            aria-label="整体下载限速"
                            data-testid="download-limit"
                            value={downloadLimit}
                            onChange={(event) =>
                              void invoke("settings", {
                                downloadLimit: Number(event.target.value),
                              })
                            }
                          >
                            {DOWNLOAD_LIMITS.map((value) => (
                              <option key={value} value={value}>
                                {limitLabel(value)}
                              </option>
                            ))}
                          </select>
                        </label>
                      </div>
                      <div className="download-list">
                        {state.downloads.map((item) => (
                          <article
                            className={`download-item${selectedDownloads.includes(item.id) ? " selected" : ""}`}
                            key={item.id}
                          >
                            <label className="download-check">
                              <input
                                type="checkbox"
                                aria-label={`选择 ${item.name}`}
                                checked={selectedDownloads.includes(item.id)}
                                onChange={() => toggleDownload(item.id)}
                              />
                            </label>
                            <div className="file-icon">
                              <DownloadIcon size={23} />
                            </div>
                            <div className="download-info">
                              <div className="download-name">
                                <strong>{item.name}</strong>
                                <span>
                                  {item.status === "completed"
                                    ? "已完成"
                                    : item.status === "paused"
                                      ? "已暂停"
                                      : item.status === "failed"
                                        ? "失败"
                                        : item.status === "queued"
                                          ? "等待中"
                                          : `${bytes(item.speed)}/s`}
                                </span>
                              </div>
                              <div className="progress">
                                <i
                                  style={{
                                    width: `${item.total ? Math.min(100, (item.received / item.total) * 100) : 0}%`,
                                  }}
                                />
                              </div>
                              <SpeedChart samples={item.samples} />
                              <div className="download-meta">
                                <span>
                                  {bytes(item.received)}
                                  {item.total ? ` / ${bytes(item.total)}` : ""}
                                </span>
                                <span>
                                  {item.connections} 个连接
                                  {item.error ? ` · ${item.error}` : ""}
                                </span>
                              </div>
                            </div>
                            <div className="download-actions">
                              {item.status === "completed" ? (
                                <IconButton
                                  label="打开文件"
                                  onClick={() =>
                                    void invoke("openDownload", { id: item.id })
                                  }
                                >
                                  <FolderOpen size={18} />
                                </IconButton>
                              ) : item.status === "failed" ? (
                                <IconButton
                                  label="重试下载"
                                  testId={`retry-download-${item.id}`}
                                  onClick={() =>
                                    void invoke("downloadAction", {
                                      id: item.id,
                                      command: "retry",
                                    })
                                  }
                                >
                                  <RefreshCw size={17} />
                                </IconButton>
                              ) : (
                                <IconButton
                                  label={item.status === "paused" ? "继续" : "暂停"}
                                  onClick={() =>
                                    void invoke("downloadAction", {
                                      id: item.id,
                                      command:
                                        item.status === "paused" ? "resume" : "pause",
                                    })
                                  }
                                >
                                  {item.status === "paused" ? (
                                    <Play size={17} />
                                  ) : (
                                    <Pause size={17} />
                                  )}
                                </IconButton>
                              )}
                              <IconButton
                                label="移除任务（保留已完成文件）"
                                onClick={() =>
                                  void invoke("downloadAction", {
                                    id: item.id,
                                    command: "remove",
                                  })
                                }
                              >
                                <X size={16} />
                              </IconButton>
                            </div>
                          </article>
                        ))}
                      </div>
                    </>
                  )}
                  <div className="info-note">
                    <Shield size={16} />
                    <span>
                      文件保存到本机下载目录。下载时需保持应用运行；Android
                      后台保活将在后续版本增强。
                    </span>
                  </div>
                </>
              )}
              {panel === "proxy" && (
                <>
                  <div
                    className={`proxy-status ${state.proxy.enabled ? "is-connected" : ""}`}
                  >
                    <div className="large-shield">
                      <ShieldCheck size={32} />
                    </div>
                    <div>
                      <h2>
                        {state.proxy.enabled
                          ? "连接已就绪"
                          : "一条专属的路，通往世界。"}
                      </h2>
                      <p>
                        {state.proxy.enabled
                          ? `当前节点：${state.proxy.node || "Mica"}`
                          : "导入 Clash YAML 订阅，即可启用浏览器内代理。"}
                      </p>
                      <span>
                        <i className={state.proxy.enabled ? "online" : ""} />
                        {state.proxy.status} ·{" "}
                        {state.proxy.coreAvailable
                          ? "mihomo 内核就绪"
                          : "当前构建未包含内核"}
                      </span>
                    </div>
                    {state.proxy.enabled && (
                      <button
                        className="subtle"
                        disabled={!!busy}
                        onClick={() =>
                          void run("disconnect", async () => {
                            await invoke("disconnectProxy");
                          })
                        }
                      >
                        断开连接
                      </button>
                    )}
                  </div>
                  <div className="settings-card">
                    <div className="card-heading">
                      <span className="feature-icon">
                        <Plus size={20} />
                      </span>
                      <div>
                        <h3>添加订阅</h3>
                        <p>支持 HTTPS Clash 订阅，或直接粘贴 YAML 配置。</p>
                      </div>
                    </div>
                    <form
                      key={privateDraftId || "normal-profile"}
                      autoComplete="off" spellCheck={false}
                      onSubmit={(event) => {
                        event.preventDefault();
                        void run("profile", async () => {
                          const result = await invoke("importProfile", {
                            tabId: state.activeId,
                            name: profileName,
                            url: profileUrl,
                            yaml: profileYaml,
                          });
                          if (result !== undefined && currentTabId.current === state.activeId) {
                            setProfileUrl(current => current === profileUrl ? "" : current);
                            setProfileYaml(current => current === profileYaml ? "" : current);
                            const excluded = Number((result as { excludedUnsafeTls?: number })?.excludedUnsafeTls || 0);
                            notify(excluded > 0 ? `订阅已导入；已排除 ${excluded} 个要求关闭证书校验的节点` : "订阅已导入");
                          }
                        });
                      }}
                    >
                      <label>
                        订阅名称
                        <input
                          required
                          maxLength={60}
                          value={profileName}
                          onChange={(event) =>
                            setProfileName(event.target.value)
                          }
                        />
                      </label>
                      <label>
                        订阅地址
                        <input
                          type="url"
                          autoComplete="off"
                          placeholder="https://…（仅保存在本机，不上传）"
                          value={profileUrl}
                          onChange={(event) =>
                            setProfileUrl(event.target.value)
                          }
                        />
                      </label>
                      <details>
                        <summary>或者，粘贴 Clash YAML</summary>
                        <textarea
                          aria-label="Clash YAML 配置"
                          rows={5}
                          placeholder={
                            "proxies:\n  - name: 我的节点\n    type: …"
                          }
                          value={profileYaml}
                          onChange={(event) =>
                            setProfileYaml(event.target.value)
                          }
                        />
                      </details>
                      <div className="form-actions">
                        <span>
                          <LockKeyhole size={13} />
                          不读取订阅中的脚本、DNS、TUN 与外部规则
                        </span>
                        <button
                          className="primary"
                          disabled={
                            !!busy ||
                            (!profileUrl.trim() && !profileYaml.trim())
                          }
                        >
                          {busy === "profile" ? (
                            <LoaderCircle size={16} className="spin" />
                          ) : (
                            <Plus size={16} />
                          )}
                          导入订阅
                        </button>
                      </div>
                    </form>
                  </div>
                  <div className="section-heading">
                    <h2>
                      我的订阅{" "}
                      <span>
                        {state.profiles.length.toString().padStart(2, "0")}
                      </span>
                    </h2>
                    <span className="muted">仅浏览器生效</span>
                  </div>
                  {state.profiles.length === 0 ? (
                    <Empty
                      icon={<Wifi size={30} />}
                      title="连接，从你的第一个订阅开始。"
                      description="Mica 不提供节点服务，需使用你自己的有效订阅。"
                    />
                  ) : (
                    state.profiles.map((profile) => (
                      <div className="profile-card" key={profile.id}>
                        <div className="profile-heading">
                          <div>
                            <h3>{profile.name}</h3>
                            <p>
                              {profile.count} 个节点 · 更新于{" "}
                              {date(profile.updated)}
                              {!!profile.excludedUnsafeTls && (
                                <> · 已排除 {profile.excludedUnsafeTls} 个不安全证书配置节点</>
                              )}
                            </p>
                          </div>
                          <div className="profile-actions">
                            <button
                              className="primary"
                              disabled={
                                !!busy ||
                                (state.proxy.profileId === profile.id &&
                                  state.proxy.enabled)
                              }
                              onClick={() =>
                                void run("connect", async () => {
                                  await invoke("connectProxy", {
                                    id: profile.id,
                                  });
                                })
                              }
                            >
                              {busy === "connect" ? (
                                <LoaderCircle size={15} className="spin" />
                              ) : (
                                <Zap size={15} />
                              )}
                              连接
                            </button>
                            <IconButton
                              label="删除订阅"
                              onClick={() => {
                                if (confirm("删除此订阅？"))
                                  void invoke("removeProfile", {
                                    id: profile.id,
                                  });
                              }}
                            >
                              <Trash2 size={16} />
                            </IconButton>
                          </div>
                        </div>
                        {state.proxy.enabled &&
                          state.proxy.profileId === profile.id && (
                            <label className="node-select">
                              当前节点
                              <select
                                value={state.proxy.node}
                                onChange={(event) =>
                                  void invoke("selectNode", {
                                    node: event.target.value,
                                  })
                                }
                              >
                                {profile.nodes.map((node) => (
                                  <option key={node}>{node}</option>
                                ))}
                              </select>
                            </label>
                          )}
                      </div>
                    ))
                  )}
                  <div className="info-note">
                    <Shield size={16} />
                    <span>
                      不修改系统代理，不接管其他 App。不保证 WebRTC／UDP
                      匿名性；这不是 VPN，也不是匿名浏览器。
                    </span>
                  </div>
                </>
              )}
              {panel === 'history' && !privateMode && <WatchPanel watch={watch} open={row=>{
                watch.continueAt(row);
                if (row.url===active?.url && !active.error) showTab(); else navigate(row.url);
              }}/>}
              {(panel === "bookmarks" || panel === "history") && (
                <LibraryPanel key={`${panel}:${state.activeId}`} kind={panel} state={state}
                  readOnly={privateMode} navigate={navigate} invoke={invoke}
                  historyTab={historyTab} onHistoryTab={setHistoryTab} />
              )}
              {panel === "credentials" && (
                <CredentialsPanel state={state} readOnly={privateMode} invoke={invoke}
                  close={showTab} notify={m => notify(m, null)} />
              )}
              {panel === "scripts" && (
                <UserScriptsPanel
                  key={privateDraftId || "normal-scripts"}
                  scripts={state.scripts}
                  platform={state.platform}
                  notify={message => notify(message, state.activeId)}
                />
              )}
              {panel === "settings" && (
                <>
                  <p className="panel-description">
                    不必适应浏览器，让 Mica 适应你。
                  </p>
                  <div className="settings-card">
                    <h3>
                      <SlidersHorizontal size={18} />
                      外观与日常
                    </h3>
                    <div className="setting-row theme-setting-row">
                      <div>
                        <strong>界面主题</strong>
                        <p>影响浏览器界面与支持配色偏好的网站，不强制所有网页变暗。</p>
                      </div>
                      <div className="segmented" role="group" aria-label="界面主题" data-testid="theme-options">
                        {(["light", "dark", "system"] as const).map(
                          (theme, i) => (
                            <button
                              className={
                                state.settings.theme === theme ? "active" : ""
                              }
                              key={theme}
                              aria-pressed={state.settings.theme === theme}
                              aria-label={["日间", "夜间", "跟随系统"][i]}
                              data-testid={`theme-${theme}`}
                              onClick={() => void invoke("settings", { theme })}
                            >
                              {
                                [
                                  <Sun size={14} />,
                                  <Moon size={14} />,
                                  <Settings2 size={14} />,
                                ][i]
                              }
                              {["日间", "夜间", "跟随系统"][i]}
                            </button>
                          ),
                        )}
                      </div>
                    </div>
                    <SearchSettings state={state} invoke={invoke} />
                    <div className="setting-row">
                      <div>
                        <strong>每个任务的下载连接数</strong>
                        <p>服务器不支持分段时自动使用单连接。</p>
                      </div>
                      <select
                        aria-label="下载连接数"
                        value={state.settings.connections}
                        onChange={(event) =>
                          void invoke("settings", {
                            connections: Number(event.target.value),
                          })
                        }
                      >
                        {[2, 4, 8, 16].map((n) => (
                          <option value={n} key={n}>
                            {n} 个连接
                          </option>
                        ))}
                      </select>
                    </div>
                    <div className="setting-row">
                      <div>
                        <strong>整体下载限速</strong>
                        <p>限制所有下载任务合计速度；下载中心也可随时调整。</p>
                      </div>
                      <select
                        aria-label="整体下载限速"
                        value={downloadLimit}
                        onChange={(event) =>
                          void invoke("settings", {
                            downloadLimit: Number(event.target.value),
                          })
                        }
                      >
                        {DOWNLOAD_LIMITS.map((value) => (
                          <option value={value} key={value}>
                            {limitLabel(value)}
                          </option>
                        ))}
                      </select>
                    </div>
                    <DnsSettings state={state} invoke={bridge.invoke} />
                    <MobileSettings state={state} invoke={invoke} />
                    <div className="setting-row">
                      <div>
                        <strong>恢复上次的标签页</strong>
                        <p>下次启动，从离开的地方继续。</p>
                      </div>
                      <button
                        role="switch"
                        aria-checked={state.settings.restoreSession}
                        aria-label="恢复上次的标签页"
                        className={`toggle ${state.settings.restoreSession ? "on" : ""}`}
                        onClick={() =>
                          void invoke("settings", {
                            restoreSession: !state.settings.restoreSession,
                          })
                        }
                      >
                        <i />
                      </button>
                    </div>
                    <SleepSettings state={state} invoke={invoke} />
                  </div>
                  <div className="settings-card">
                    <h3><Shield size={18} />隐私与广告拦截</h3>
                    <div className="setting-row">
                      <div>
                        <strong>{state.adBlock.enabled ? "已开启广告拦截" : "已关闭广告拦截"}</strong>
                        <p>{hasPrivateTabs && state.platform === "android" ? "有无痕页打开，关闭全部无痕页后才能开启 Android 调试。" : "管理自定义规则、网站白名单和无痕标签。"}</p>
                      </div>
                      <button type="button" className="subtle" onClick={() => openPanel("privacy")}>管理隐私</button>
                    </div>
                  </div>
                  <div className="settings-card">
                    <h3><Puzzle size={18} />插件与用户脚本</h3>
                    <div className="setting-row scripts-setting-row">
                      <div>
                        <strong>{state.scripts.length} 个脚本 · {state.scripts.filter((script) => script.enabled).length} 个已启用</strong>
                        <p>轻量页面脚本，非 Chrome 扩展。安装前请审阅源码与匹配范围。</p>
                      </div>
                      <button type="button" className="subtle" data-testid="settings-open-scripts" onClick={() => openPanel("scripts")}>
                        管理用户脚本<ChevronRight size={14} />
                      </button>
                    </div>
                  </div>
                  <div className="settings-card developer-card">
                    <h3><Code2 size={18} />开发者工具</h3>
                    <div className="setting-row">
                      <div>
                        <strong>开发者模式</strong>
                        <p>默认关闭。允许本机诊断当前网页，不授予脚本原生权限。</p>
                      </div>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={state.settings.developerMode}
                        aria-label="开发者模式"
                        data-testid="developer-mode-toggle"
                        className={`toggle ${state.settings.developerMode ? "on" : ""}`}
                        disabled={!!busy}
                        onClick={() => {
                          if (state.settings.developerMode) {
                            setDeveloperConfirmation(null);
                            void run("developer", async () => {
                              await invoke("settings", { developerMode: false, webDebugging: false });
                            });
                          } else setDeveloperConfirmation("developer");
                        }}
                      ><i /></button>
                    </div>
                    {developerConfirmation === "developer" && (
                      <div className="developer-confirmation" role="group" aria-labelledby="developer-warning-title" data-testid="developer-confirmation">
                        <strong id="developer-warning-title">仅向你信任的本机诊断工具开放</strong>
                        <p>开发者工具可以读取、修改网页内容、执行 JavaScript，并可能查看登录会话和敏感数据。不要按陌生人的指示粘贴或执行代码。Android 的 USB WebView 调试需要在下方单独授权。</p>
                        <div>
                          <button type="button" className="subtle" disabled={!!busy} onClick={() => setDeveloperConfirmation(null)}>取消</button>
                          <button type="button" className="primary" data-testid="developer-confirm-enable" disabled={!!busy} onClick={() => void run("developer", async () => {
                            await invoke("settings", { developerMode: true });
                            setDeveloperConfirmation(null);
                          })}>了解并开启开发者模式</button>
                        </div>
                      </div>
                    )}
                    {state.platform === "android" ? (
                      <>
                        <div className="setting-row usb-debug-row">
                          <div>
                            <strong>允许 USB WebView 调试（本次会话）</strong>
                            <p>仅开发者模式可用。应用进入后台或重启时自动关闭。</p>
                          </div>
                          <button
                            type="button"
                            role="switch"
                            aria-checked={state.settings.webDebugging}
                            aria-label="允许 USB WebView 调试（本次会话）"
                            data-testid="web-debugging-toggle"
                            className={`toggle ${state.settings.webDebugging ? "on" : ""}`}
                            disabled={!!busy || !state.settings.developerMode || debugBlocked}
                            title={debugBlocked ? "请等待无痕页完全关闭" : undefined}
                            onClick={() => {
                              if (state.settings.webDebugging) {
                                setDeveloperConfirmation(null);
                                void run("usb", async () => { await invoke("settings", { webDebugging: false }); });
                              } else setDeveloperConfirmation("usb");
                            }}
                          ><i /></button>
                        </div>
                        {developerConfirmation === "usb" && state.settings.developerMode && (
                          <div className="developer-confirmation" role="group" aria-labelledby="usb-warning-title" data-testid="web-debugging-confirmation">
                            <strong id="usb-warning-title">所有 WebView 都可能被检查</strong>
                            <p>Android 调试开关作用于整个应用：包括浏览器界面、全部网页和登录会话，可能暴露页面内容、存储及敏感数据。请仅连接你信任并授权 USB 调试的电脑，使用后立即关闭。</p>
                            <div>
                              <button type="button" className="subtle" disabled={!!busy} onClick={() => setDeveloperConfirmation(null)}>取消</button>
                              <button type="button" className="primary" data-testid="web-debugging-confirm-enable" disabled={!!busy} onClick={() => void run("usb", async () => {
                                await invoke("settings", { webDebugging: true });
                                setDeveloperConfirmation(null);
                              })}>仅本次会话允许调试</button>
                            </div>
                          </div>
                        )}
                        <div className="setting-row developer-inspect-row">
                          <div>
                            <strong>通过可信电脑检查网页</strong>
                            <p>连接 USB 后，在电脑 Chromium 浏览器中打开 chrome://inspect/#devices；需要手机的开发者选项与 USB 调试授权。</p>
                          </div>
                          <button type="button" className="subtle" data-testid="open-devtools" disabled={!!busy || !state.settings.developerMode} onClick={() => void run("inspect", async () => { await invoke("openDevTools"); })}>
                            <Code2 size={15} />查看检查说明
                          </button>
                        </div>
                      </>
                    ) : (
                      <div className="setting-row developer-inspect-row">
                        <div>
                          <strong>检查当前网页</strong>
                          <p>只打开当前 HTTP(S) 网页的 DevTools，不检查浏览器界面。{!inspectablePage ? "请先打开一个普通网页。" : "仅限本机诊断使用。"}</p>
                        </div>
                        <button type="button" className="subtle" data-testid="open-devtools" disabled={!!busy || !state.settings.developerMode || !inspectablePage} onClick={() => void run("inspect", async () => { await invoke("openDevTools"); })}>
                          <Code2 size={15} />检查当前网页
                        </button>
                      </div>
                    )}
                  </div>
                  <BackupSettings state={state} invoke={bridge.invoke} readOnly={privateMode} />
                  <div className="settings-card about-card">
                    <div className="about-brand">
                      <MicaMark />
                      <div>
                        <h2>
                          Mica<span>.</span>
                        </h2>
                        <p>
                          让浏览，轻一点。{" "}
                          <span>v{state.version}{isPreview ? ' · Preview' : state.platform === 'android' && state.version.includes('-dev') ? ' · Dev' : ''}</span>
                        </p>
                      </div>
                    </div>
                    <div className="about-description">
                      Windows 使用 Chromium，Android 使用系统
                      WebView。界面共享，体验一致。这个项目还在成长，尚不是经过安全审计的生产级浏览器。
                    </div>
                    <div className="update-row">
                      <div>
                        <strong>检查新版本</strong>
                        <p>
                          {update
                            ? update.message || (update.available
                              ? `发现新版本 ${update.version}`
                              : "当前已是最新正式版本")
                            : "通过 GitHub Releases 稳定通道检查；预览草稿不参与更新"}
                        </p>
                      </div>
                      <button
                        className="subtle"
                        disabled={!!busy}
                        onClick={() =>
                          void run("update", async () => {
                            const result = await invoke("checkUpdate");
                            if (result) setUpdate(result as typeof update);
                          })
                        }
                      >
                        {busy === "update" ? (
                          <LoaderCircle size={15} className="spin" />
                        ) : (
                          <RefreshCw size={15} />
                        )}
                        检查更新
                      </button>
                    </div>
                    {update?.available && (
                      <div className="update-banner">
                        <span>
                          新版本准备好了，升级前会打开官方发布页，由你确认。
                        </span>
                        <button
                          className="primary"
                          onClick={() =>
                            void invoke("openRelease", { url: update.url })
                          }
                        >
                          前往更新 <ExternalLink size={14} />
                        </button>
                      </div>
                    )}
                    <div className="about-links">
                      <button
                        onClick={() =>
                          void invoke("openExternal", {
                            url: "https://github.com/smcloudcat/mica",
                          })
                        }
                      >
                        <BookOpen size={15} />
                        开源仓库
                        <ArrowUpRight size={13} />
                      </button>
                      <span>GPL-3.0 · 不含遥测与广告</span>
                    </div>
                  </div>
                  <div className="info-note">
                    <CircleHelp size={16} />
                    <span>
                      支持本机密码本和用户脚本，不支持 Chrome 扩展或账号同步。
                      {state.platform === 'windows' && 'Windows 安装包未配置代码签名，首次运行可能触发 SmartScreen。'}
                    </span>
                  </div>
                </>
              )}
            </div>
          )}
        </div>
        {android && !androidWide && <nav className="mobile-bottom" data-testid="mobile-dock" aria-label="底部导航">
          <button type="button" data-testid="mobile-back" disabled={!panel && !active?.canGoBack} onClick={() => panel ? showTab() : void invoke('back', { tabId: state.activeId })}>
            <ArrowLeft size={20} /><span>后退</span>
          </button>
          <button type="button" data-testid="mobile-forward" disabled={!!panel || !active?.canGoForward} onClick={() => void invoke('forward', { tabId: state.activeId })}>
            <ArrowRight size={20} /><span>前进</span>
          </button>
          <button type="button" className={`tabs-trigger${panel === 'tabs' ? ' active' : ''}`} data-testid="mobile-tabs"
            aria-pressed={panel === 'tabs'} onClick={() => openPanel('tabs')}>
            <span className="tabs-count">{state.tabs.length}</span><small>标签页</small>
          </button>
          <button type="button" data-testid="mobile-new" onClick={() => void newTab()}><Plus size={20} /><span>新建</span></button>
          <button type="button" data-testid="mobile-more" aria-expanded={drawer && !androidWide} aria-controls="mica-sidebar" onClick={openDrawer}>
            <Ellipsis size={20} /><span>更多</span>
          </button>
        </nav>}
      </main>
      {toast && (
        <div className="toast" role="status">
          <CircleHelp size={17} />
          <span>{toast.message}</span>
          <button aria-label="关闭提示" onClick={() => setToast(null)}>
            <X size={14} />
          </button>
        </div>
      )}
    </div>
  );
}
