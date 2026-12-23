import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type FormEvent,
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
import { bridge, isPreview } from "./bridge";
import UserScriptsPanel from "./UserScriptsPanel";
import PrivacyPanel from "./PrivacyPanel";
import type { Snapshot } from "./types";

type Panel =
  "downloads" | "proxy" | "bookmarks" | "history" | "scripts" | "privacy" | "settings" | null;
const initial: Snapshot = {
  platform: isPreview ? "preview" : window.MicaAndroid ? "android" : "windows",
  version: "0.3.1",
  privateAvailable: false,
  adBlock: { enabled: true, custom: [], allow: [], builtIn: 0 },
  tabs: [],
  activeId: "",
  bookmarks: [],
  history: [],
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
    scripts: Array.isArray(snapshot.scripts) ? snapshot.scripts : [],
    settings: { ...initial.settings, ...snapshot.settings },
  };
}
const quickLinks = [
  {
    name: "GitHub",
    url: "https://github.com",
    letter: "G",
    color: "#282c35",
    sub: "灵感与代码",
  },
  {
    name: "哔哩哔哩",
    url: "https://www.bilibili.com",
    letter: "哔",
    color: "#eb86a5",
    sub: "发现好内容",
  },
  {
    name: "知乎",
    url: "https://www.zhihu.com",
    letter: "知",
    color: "#6c9be8",
    sub: "每一个好问题",
  },
  {
    name: "少数派",
    url: "https://sspai.com",
    letter: "π",
    color: "#cb7774",
    sub: "让效率有温度",
  },
];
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
}: {
  children: ReactNode;
  label: string;
  onClick?: () => void;
  className?: string;
  disabled?: boolean;
  testId?: string;
}) {
  return (
    <button
      type="button"
      title={label}
      aria-label={label}
      data-testid={testId}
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
  const [panel, setPanel] = useState<Panel>(null);
  const [drawer, setDrawer] = useState(false);
  const [toast, setToast] = useState<{ message: string; tabId: string | null } | null>(null);
  const currentTabId = useRef("");
  const [address, setAddress] = useState("");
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
  const notify = useCallback((message: string, tabId: string | null = currentTabId.current) => {
    if (tabId === null || tabId === currentTabId.current) setToast({ message, tabId });
  }, []);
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
        if (event.command === "focusAddress") {
          addressRef.current?.focus();
          addressRef.current?.select();
        } else if (event.command === "downloads" || event.command === "scripts") {
          setPanel(event.command);
          setDrawer(false);
        } else {
          setPanel(null);
          setDrawer(false);
        }
      } else notify(event.message, event.global ? null : currentTabId.current);
    });
    return () => {
      alive = false;
      unsubscribe();
    };
  }, [notify]);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => setToast(null), 4200);
    return () => clearTimeout(t);
  }, [toast]);
  useLayoutEffect(() => {
    setAddress(home ? "" : (active?.url ?? ""));
  }, [state.activeId, active?.url, home]);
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
          visible: !home && !panel && !drawer,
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
  }, [home, panel, drawer, state.activeId, state.viewportRevision]);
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
      if (!(event.ctrlKey || event.metaKey)) return;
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
  }, [invoke, active, home]);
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
  const submitAddress = (event: FormEvent) => {
    event.preventDefault();
    addressRef.current?.blur();
    navigate(address);
  };
  const openPanel = (next: Panel) => {
    setPanel((p) => (p === next ? null : next));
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
  const titles: Record<NonNullable<Panel>, string> = {
    downloads: "下载中心",
    proxy: "连接与订阅",
    bookmarks: "我的收藏",
    history: "浏览足迹",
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

  return (
    <div className={`app platform-${state.platform}${privateMode ? " private-mode" : ""}`}>
      {drawer && (
        <button
          className="drawer-scrim"
          aria-label="关闭侧栏"
          onClick={() => setDrawer(false)}
        />
      )}
      <aside className={`sidebar ${drawer ? "open" : ""}`}>
        <div className="brand">
          <MicaMark />
          <span>
            mica<span className="brand-dot">.</span>
          </span>
          <span className="alpha">PREVIEW</span>
        </div>
        <button
          className="space-selector"
          onClick={() => openPanel("privacy")}
          aria-label="隐私与广告拦截"
        >
          <span className="avatar">{privateMode ? <VenetianMask size={18} /> : <Shield size={17} />}</span>
          <span>
            {privateMode ? "正在无痕浏览" : "隐私与广告拦截"}
            <small>{filterPaused ? "当前未拦截" : home ? "管理规则与无痕标签" : `本页已拦截 ${active?.blockedCount ?? 0} 次`}</small>
          </span>
          <ChevronRight size={14} />
        </button>
        <div className="section-label">
          WORKSPACE <span>{state.tabs.length.toString().padStart(2, "0")}</span>
        </div>
        <div className="tab-list" role="tablist" aria-label="浏览器标签页">
          {state.tabs.map((tab) => (
            <div
              className={`tab-row ${tab.isPrivate ? "private-tab" : ""} ${tab.id === state.activeId && !panel ? "active" : ""}`}
              key={tab.id}
            >
              <button
                role="tab"
                aria-selected={tab.id === state.activeId}
                onClick={async () => {
                  if (await invoke("switchTab", { id: tab.id }) === undefined) return;
                  setPanel(null);
                  setDrawer(false);
                }}
              >
                <span className="tab-icon">
                  {tab.isPrivate ? (
                    <VenetianMask size={17} aria-label="无痕" />
                  ) : tab.loading ? (
                    <LoaderCircle size={16} className="spin" />
                  ) : tab.url === "mica://newtab" ? (
                    <MicaMark small />
                  ) : (
                    <Globe2 size={16} />
                  )}
                </span>
                <span>{tab.title || "正在加载…"}</span>
              </button>
              <button
                className="tab-close"
                aria-label={`关闭 ${tab.title}`}
                onClick={() => void invoke("closeTab", { id: tab.id })}
              >
                <X size={12} />
              </button>
            </div>
          ))}
          <button
            className="new-tab"
            onClick={async () => {
              if (await invoke("newTab", { isPrivate: false }) === undefined) return;
              setPanel(null);
              setDrawer(false);
            }}
          >
            <Plus size={17} />
            <span>{privateMode ? "新建普通标签页" : "新标签页"}</span>
            {!privateMode && <kbd>Ctrl T</kbd>}
          </button>
          <button type="button" className="new-tab private-new" data-testid="new-private"
            onClick={() => state.privateAvailable ? void openPrivate() : openPanel("privacy")}>
            <VenetianMask size={17} /> 新建无痕页
            {state.platform === "windows" && <kbd>Ctrl ⇧ N</kbd>}
          </button>
        </div>
        <div className="sidebar-divider" />
        <div className="section-label">YOUR COLLECTIONS</div>
        <button
          className={`side-item ${panel === "bookmarks" ? "selected" : ""}`}
          onClick={() => openPanel("bookmarks")}
        >
          <Star size={17} />
          <span>我的收藏</span>
          <span className="count">{state.bookmarks.length || ""}</span>
        </button>
        <button
          className={`side-item ${panel === "history" ? "selected" : ""}`}
          onClick={() => openPanel("history")}
        >
          <History size={17} />
          <span>浏览足迹</span>
        </button>
        <button
          className={`side-item ${panel === "scripts" ? "selected" : ""}`}
          data-testid="open-scripts"
          aria-label="插件与用户脚本"
          onClick={() => openPanel("scripts")}
        >
          <Puzzle size={17} />
          <span>插件与用户脚本</span>
          <span className="count">{state.scripts.length || ""}</span>
        </button>
        <div className="sidebar-spacer" />
        <button
          className={`connection-card ${state.proxy.enabled ? "connected" : ""}`}
          onClick={() => openPanel("proxy")}
        >
          <span className="connection-icon">
            <ShieldCheck size={19} />
          </span>
          <span>
            <strong>
              {state.proxy.enabled ? "代理已连接" : "由你掌控的连接"}
            </strong>
            <small>
              <i className={state.proxy.enabled ? "online" : ""} />
              {state.proxy.enabled
                ? state.proxy.node || "浏览器专属代理"
                : "Clash 订阅 · 随时连接"}
            </small>
          </span>
          <ChevronRight size={15} />
        </button>
        <div className="sidebar-bottom">
          <button
            className={panel === "downloads" ? "selected" : ""}
            onClick={() => openPanel("downloads")}
          >
            <ArrowDownToLine size={18} />
            <span>下载</span>
            {activeDownloads > 0 && <b>{activeDownloads}</b>}
          </button>
          <button
            className={panel === "settings" ? "selected" : ""}
            onClick={() => openPanel("settings")}
          >
            <Settings2 size={18} />
            <span>设置</span>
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
        <div className="sidebar-footnote">
          为好奇心，留一扇窗。<span>v{state.version}</span>
        </div>
      </aside>

      <main className="main-shell">
        <header className="toolbar">
          <IconButton
            label="标签页与菜单"
            className="mobile-menu"
            onClick={() => setDrawer(!drawer)}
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
            <IconButton
              label="刷新"
              onClick={() =>
                home
                  ? notify("新的一页，已经为你准备好了")
                  : void invoke("reload")
              }
            >
              <RefreshCw size={15} className={active?.loading ? "spin" : ""} />
            </IconButton>
          </div>
          <form className="address-bar" onSubmit={submitAddress}>
            <span className="address-symbol">
              {home ? (
                <Search size={15} />
              ) : active?.url.startsWith("https:") ? (
                <LockKeyhole size={14} />
              ) : (
                <Globe2 size={15} />
              )}
            </span>
            {privateMode && <span className="private-badge"><VenetianMask size={14} />无痕</span>}
            <input
              key={state.activeId}
              ref={addressRef}
              autoComplete="off" autoCorrect="off" spellCheck={false} autoCapitalize="off"
              aria-label="地址栏"
              placeholder="搜索，或输入网址"
              value={address}
              onChange={(event) => setAddress(event.target.value)}
              onFocus={(event) => event.target.select()}
            />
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
              disabled={home}
              onClick={() =>
                void invoke(bookmarked ? "removeBookmark" : "bookmark", {
                  url: active?.url, tabId: state.activeId,
                })
              }
            >
              <Star size={15} fill={bookmarked ? "currentColor" : "none"} />
            </IconButton>}
          </form>
          <div className="toolbar-actions">
            <IconButton
              label="连接与订阅"
              className={state.proxy.enabled ? "green" : ""}
              onClick={() => openPanel("proxy")}
            >
              <ShieldCheck size={18} />
            </IconButton>
            <IconButton label="下载中心" onClick={() => openPanel("downloads")}>
              <ArrowDownToLine size={18} />
            </IconButton>
            <IconButton label="偏好设置" onClick={() => openPanel("settings")}>
              <Ellipsis size={20} />
            </IconButton>
          </div>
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

        <div className="page-area">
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
          {home && !panel && !privateMode && (
            <div className="home-page">
              <div className="home-topline">
                <span>
                  <i /> YOUR QUIET CORNER OF THE INTERNET
                </span>
                <span>
                  {new Date().toLocaleDateString("zh-CN", {
                    month: "long",
                    day: "numeric",
                    weekday: "long",
                  })}
                </span>
              </div>
              <section className="hero">
                <Landscape />
                <div className="hero-content">
                  <div className="greeting">
                    <span className="tiny-spark">✦</span> {greeting}
                  </div>
                  <h1>
                    世界很大。
                    <br />从<span>好奇</span>开始。
                  </h1>
                  <p>
                    少一点打扰，多一点发现。
                    <br className="mobile-break" /> 欢迎来到你的 Mica。
                  </p>
                  <form
                    className="hero-search"
                    onSubmit={(event) => {
                      event.preventDefault();
                      navigate(search);
                    }}
                  >
                    <Search size={21} />
                    <input
                      aria-label="搜索世界"
                      placeholder="你今天想探索什么？"
                      value={search}
                      onChange={(event) => setSearch(event.target.value)}
                    />
                    <button type="submit" aria-label="开始搜索">
                      <ArrowRight size={19} />
                    </button>
                  </form>
                  <div className="search-caption">
                    <LockKeyhole size={11} />
                    <span>浏览记录只保存在本机</span>
                    <span className="caption-dot">·</span>
                    <span>
                      {state.settings.searchEngine === "bing"
                        ? "Bing"
                        : "DuckDuckGo"}{" "}
                      搜索
                    </span>
                  </div>
                </div>
                <div className="landscape-caption">
                  <span>PAUSE. BREATHE. EXPLORE.</span>
                  <span>山野之间，灵感自来</span>
                </div>
              </section>
              <section className="favorites-section">
                <div className="section-heading">
                  <h2>
                    常去的地方 <span>FAVORITES</span>
                  </h2>
                  <button onClick={() => openPanel("bookmarks")}>
                    全部收藏 <ArrowUpRight size={14} />
                  </button>
                </div>
                <div className="quick-links">
                  {quickLinks.map((link) => (
                    <button
                      className="quick-link"
                      key={link.name}
                      onClick={() => navigate(link.url)}
                    >
                      <span
                        className="site-mark"
                        style={{
                          backgroundColor: `${link.color}13`,
                          color: link.color,
                        }}
                      >
                        {link.letter}
                      </span>
                      <span>
                        <strong>{link.name}</strong>
                        <small>{link.sub}</small>
                      </span>
                      <ArrowUpRight size={15} />
                    </button>
                  ))}
                </div>
              </section>
              <section className="home-cards">
                <button
                  className="feature-card proxy-feature"
                  onClick={() => openPanel("proxy")}
                >
                  <div className="feature-top">
                    <span className="feature-icon">
                      <ShieldCheck size={21} />
                    </span>
                    <span
                      className={`pill ${state.proxy.enabled ? "success" : ""}`}
                    >
                      <i />
                      {state.proxy.enabled ? "已连接" : "随心连接"}
                    </span>
                  </div>
                  <h3>连接世界，不必繁琐。</h3>
                  <p>
                    内置 Clash 订阅管理，
                    <br />
                    只为浏览器建立专属连接。
                  </p>
                  <span className="feature-link">
                    {state.proxy.enabled ? "管理我的连接" : "添加第一个订阅"}{" "}
                    <ArrowRight size={15} />
                  </span>
                  <div className="orbit o1" />
                  <div className="orbit o2" />
                  <div className="orbit o3" />
                </button>
                <button
                  className="feature-card download-feature"
                  onClick={() => openPanel("downloads")}
                >
                  <div className="feature-top">
                    <span className="feature-icon">
                      <Zap size={21} />
                    </span>
                    <span className="tag-label">BUILT FOR SPEED</span>
                  </div>
                  <h3>好东西，不用久等。</h3>
                  <p>
                    最多 16 连接并行下载，
                    <br />
                    暂停、续传，每一步都从容。
                  </p>
                  <span className="feature-link">
                    打开下载中心 <ArrowRight size={15} />
                  </span>
                  <div className="speed-lines">
                    <i />
                    <i />
                    <i />
                    <i />
                  </div>
                </button>
              </section>
              <footer className="home-footer">
                <span>
                  <MicaMark small /> 让浏览，轻一点。
                </span>
                <span>
                  MADE FOR YOUR CURIOSITY <i />
                </span>
              </footer>
              {isPreview && (
                <div className="preview-note">
                  <CircleHelp size={14} />
                  界面预览模式 · 真实浏览、代理与下载请运行 Windows／Android
                  应用
                </div>
              )}
            </div>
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
            <div className="panel-page">
              <div className="panel-header">
                <div>
                  <span className="eyebrow">YOUR MICA, YOUR WAY</span>
                  <h1>
                    {titles[panel]}
                    <span>.</span>
                  </h1>
                </div>
                <IconButton
                  label="返回浏览"
                  className="close-panel"
                  onClick={() => setPanel(null)}
                >
                  <X size={20} />
                </IconButton>
              </div>
              {panel === "privacy" && (
                <PrivacyPanel key={state.activeId} state={state} host={site} openPrivate={openPrivate} invoke={invoke} back={() => setPanel(null)} />
              )}
              {panel === "downloads" && (
                <>
                  <div className="panel-intro">
                    <p>
                      快一点，也稳一点。Range 分段并行，不支持时自动回退单连接。
                    </p>
                    <span className="pill">
                      {state.settings.connections} 连接／任务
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
                    <div className="download-list">
                      {state.downloads.map((item) => (
                        <article className="download-item" key={item.id}>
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
                            ) : (
                              <IconButton
                                label={
                                  item.status === "downloading"
                                    ? "暂停"
                                    : "继续"
                                }
                                onClick={() =>
                                  void invoke("downloadAction", {
                                    id: item.id,
                                    command:
                                      item.status === "downloading"
                                        ? "pause"
                                        : "resume",
                                  })
                                }
                              >
                                {item.status === "downloading" ? (
                                  <Pause size={17} />
                                ) : (
                                  <Play size={17} />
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
              {(panel === "bookmarks" || panel === "history") && (
                <>
                  <div className="panel-intro">
                    <p>
                      {panel === "bookmarks"
                        ? "那些想再看一眼的风景，替你好好收着。"
                        : "走过的路，只留在自己的设备。"}
                    </p>
                    {panel === "history" && !!state.history.length && (
                      <button
                        className="subtle"
                        onClick={() => {
                          if (confirm("清空本机浏览历史？"))
                            void invoke("clearHistory");
                        }}
                      >
                        <Trash2 size={15} />
                        清空历史
                      </button>
                    )}
                  </div>
                  {(panel === "bookmarks" ? state.bookmarks : state.history)
                    .length === 0 ? (
                    <Empty
                      icon={
                        panel === "bookmarks" ? (
                          <Star size={32} />
                        ) : (
                          <History size={32} />
                        )
                      }
                      title={
                        panel === "bookmarks"
                          ? "好风景，值得收藏。"
                          : "每一次好奇，都值得出发。"
                      }
                      description={
                        panel === "bookmarks"
                          ? "浏览网页时，点击地址栏星标，或按 Ctrl+D。"
                          : "你访问过的网页会显示在这里。"
                      }
                    />
                  ) : (
                    <div className="collection-list">
                      {(panel === "bookmarks"
                        ? state.bookmarks
                        : state.history
                      ).map((item, index) => (
                        <div
                          className="collection-item"
                          key={`${item.url}-${index}`}
                        >
                          <button onClick={() => navigate(item.url)}>
                            <span className="collection-icon">
                              <Globe2 size={20} />
                            </span>
                            <span>
                              <strong>{item.title || item.url}</strong>
                              <small>{item.url}</small>
                            </span>
                            <time>{date(item.time)}</time>
                            <ArrowUpRight size={16} />
                          </button>
                          {panel === "bookmarks" && (
                            <IconButton
                              label="移除收藏"
                              onClick={() =>
                                void invoke("removeBookmark", { url: item.url })
                              }
                            >
                              <X size={15} />
                            </IconButton>
                          )}
                        </div>
                      ))}
                    </div>
                  )}
                </>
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
                    <div className="setting-row">
                      <div>
                        <strong>默认搜索引擎</strong>
                        <p>从地址栏，发现更多。</p>
                      </div>
                      <select
                        aria-label="默认搜索引擎"
                        value={state.settings.searchEngine}
                        onChange={(event) =>
                          void invoke("settings", {
                            searchEngine: event.target.value,
                          })
                        }
                      >
                        <option value="bing">Bing</option>
                        <option value="duckduckgo">DuckDuckGo</option>
                      </select>
                    </div>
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
                  <div className="settings-card about-card">
                    <div className="about-brand">
                      <MicaMark />
                      <div>
                        <h2>
                          Mica<span>.</span>
                        </h2>
                        <p>
                          让浏览，轻一点。{" "}
                          <span>v{state.version} · Early Preview</span>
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
                      首版边界：无 Chrome
                      扩展／密码管理器／账号同步。网页权限默认拒绝；Windows
                      安装包未配置代码签名，首次运行可能触发 SmartScreen。
                    </span>
                  </div>
                </>
              )}
            </div>
          )}
        </div>
        <nav className="mobile-bottom" aria-label="底部导航">
          <button
            className={!panel ? "active" : ""}
            onClick={async () => {
              if (await invoke("newTab") === undefined) return;
              setPanel(null);
            }}
          >
            <Home size={20} />
            <span>主页</span>
          </button>
          <button
            className={panel === "bookmarks" ? "active" : ""}
            onClick={() => openPanel("bookmarks")}
          >
            <Star size={20} />
            <span>收藏</span>
          </button>
          <button className="tabs-trigger" onClick={() => setDrawer(true)}>
            <span>{state.tabs.length}</span>
            <small>标签页</small>
          </button>
          <button
            className={panel === "downloads" ? "active" : ""}
            onClick={() => openPanel("downloads")}
          >
            <ArrowDownToLine size={20} />
            <span>下载</span>
          </button>
          <button
            className={panel === "proxy" ? "active" : ""}
            onClick={() => openPanel("proxy")}
          >
            <ShieldCheck size={20} />
            <span>连接</span>
          </button>
        </nav>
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
