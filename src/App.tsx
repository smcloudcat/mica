import {
  useCallback,
  useEffect,
  useLayoutEffect,
  useRef,
  useState,
  type ButtonHTMLAttributes,
  type ReactNode,
} from "react";
import { Button } from "./ui/Button";
import { Notice } from "./ui/Notice";
import { EmptyState, ErrorState, OfflineBanner, SlowLoadProgress, classifyConnectionCause } from "./ui/State";
import {
  ArrowDown,
  ArrowDownToLine,
  ArrowLeft,
  ArrowRight,
  ArrowUpRight,
  ChevronDown,
  ChevronRight,
  CircleHelp,
  Clock3,
  Copy,
  Download as DownloadIcon,
  Ellipsis,
  FolderOpen,
  Globe2,
  History,
  Info,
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
import SettingsPanel, { SETTINGS_GROUP_TITLES, type SettingsRoute } from "./SettingsPanel";
import MicaMark from "./MicaMark";
import { DOWNLOAD_LIMITS, limitLabel } from "./download-limits";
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
  version: "0.8.2",
  // -1 表示“尚未收到真实快照”的占位基线；原生 bookmarkRevision/historyRevision/searchQueryRevision 恒为 >=0（进程冷启动从 0 起算）。
  // 若占位值写 0，冷启动首份全量快照（修订号 0 但已有持久化资料）会被 sameXxx 误判为未变化，把真实数组覆盖回占位空数组。
  bookmarkRevision: -1,
  historyRevision: -1,
  searchQueryRevision: -1,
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
// 修订号未变的资料集合沿用上一份数组引用，配合 library.ts 的按修订号索引缓存，
// 让无关快照（例如标签加载状态变化）也能命中同一份收藏／历史／搜索记录索引。
// Android 推送快照在修订号未变时会省略大数组，这里按修订号沿用上一份。
function normalizeSnapshot(snapshot: Snapshot, previous?: Snapshot): Snapshot {
  const sameBookmarks = previous !== undefined && previous.bookmarkRevision === snapshot.bookmarkRevision;
  const sameHistory = previous !== undefined && previous.historyRevision === snapshot.historyRevision;
  const sameSearchQueries = previous !== undefined && previous.searchQueryRevision === snapshot.searchQueryRevision;
  const next: Snapshot = {
    ...snapshot,
    adBlock: snapshot.adBlock ?? initial.adBlock,
    privateAvailable: snapshot.privateAvailable === true,
    bookmarks: Array.isArray(snapshot.bookmarks) ? snapshot.bookmarks : previous !== undefined && sameBookmarks ? previous.bookmarks : [],
    history: Array.isArray(snapshot.history) ? snapshot.history : previous !== undefined && sameHistory ? previous.history : [],
    searchQueries: Array.isArray(snapshot.searchQueries) ? snapshot.searchQueries : previous !== undefined && sameSearchQueries ? previous.searchQueries : [],
    searchQueryRevision: snapshot.searchQueryRevision ?? 0,
    credentials: Array.isArray(snapshot.credentials) ? snapshot.credentials : [],
    credentialRevision: snapshot.credentialRevision ?? 0,
    credentialsLocked: snapshot.credentialsLocked === true,
    scripts: Array.isArray(snapshot.scripts) ? snapshot.scripts : [],
    settings: { ...initial.settings, ...snapshot.settings },
  };
  if (previous) {
    if (sameBookmarks) next.bookmarks = previous.bookmarks;
    if (sameHistory) next.history = previous.history;
    if (sameSearchQueries) next.searchQueries = previous.searchQueries;
  }
  return next;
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
  const [settingsRoute, setSettingsRoute] = useState<SettingsRoute>('home');
  const [settingsQuery, setSettingsQuery] = useState('');
  const [settingsFocus, setSettingsFocus] = useState('');
  const [startAutoEdit, setStartAutoEdit] = useState(false);
  const settingsBackRef = useRef<(() => boolean) | null>(null);
  const settingsHomeScroll = useRef(0);
  // 设置内的返回栈：从分组进入二级页（如 高级与关于 → 关于与版本）时逐层退回，而不是一步跳回首页。
  const settingsStack = useRef<Array<{ route: SettingsRoute; focusId: string }>>([]);
  const [historyTab, setHistoryTab] = useState<'visits' | 'queries' | 'watch'>('visits');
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
  // 需要重试或处理的失败不用 toast 承载：就地持久显示，直到关闭或下一次操作成功。
  const [actionError, setActionError] = useState<string | null>(null);
  // 在线状态供「断」横幅区分网络原因：离线事件比错误文案更早、更可靠。
  const [online, setOnline] = useState(() => (typeof navigator === "undefined" ? true : navigator.onLine !== false));
  useEffect(() => {
    if (typeof window === "undefined") return;
    const up = () => setOnline(true);
    const down = () => setOnline(false);
    window.addEventListener("online", up);
    window.addEventListener("offline", down);
    return () => {
      window.removeEventListener("online", up);
      window.removeEventListener("offline", down);
    };
  }, []);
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
  const [systemDark, setSystemDark] = useState(() =>
    window.matchMedia("(prefers-color-scheme: dark)").matches,
  );
  const [profileName, setProfileName] = useState("我的订阅");
  const [profileUrl, setProfileUrl] = useState("");
  const [profileYaml, setProfileYaml] = useState("");
  const [downloadUrl, setDownloadUrl] = useState("");
  const [proxyFormOpen, setProxyFormOpen] = useState(false);
  const [selectedDownloads, setSelectedDownloads] = useState<string[]>([]);
  const viewport = useRef<HTMLDivElement>(null);
  const addressRef = useRef<HTMLInputElement>(null);
  const busyLock = useRef(false);
  const active = state.tabs.find((t) => t.id === state.activeId);
  const home = !active || active.url === "mica://newtab";
  const pageErrorCause = !home && !panel && active?.error
    ? classifyConnectionCause(active.error, { proxyEnabled: state.proxy.enabled, online })
    : null;
  const pageLoading = !home && !panel && !!active?.loading;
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
  const dismissPanel = useCallback(() => {
    settingsBackRef.current = null;
    settingsStack.current = [];
    setSettingsRoute('home'); setSettingsFocus('');
    setPanel(null); restorePanelFocus();
  }, [restorePanelFocus]);
  const openSettingsRoute = useCallback((route: SettingsRoute, focusId = '') => {
    const page = typeof document !== 'undefined' ? document.querySelector<HTMLElement>('.panel-page') : null;
    if (route === 'home') settingsStack.current = [];
    else if (settingsRoute !== 'home' && route !== settingsRoute) {
      settingsStack.current.push({ route: settingsRoute, focusId: settingsFocus });
    }
    if (settingsRoute === 'home' && route !== 'home' && page) settingsHomeScroll.current = page.scrollTop;
    setSettingsRoute(route); setSettingsFocus(focusId);
    if (page) {
      if (route === 'home') requestAnimationFrame(() => { page.scrollTop = settingsHomeScroll.current; });
      else page.scrollTop = 0;
    }
  }, [settingsRoute, settingsFocus]);
  const goBackFromPanel = useCallback(() => {
    if (panel === 'settings' && settingsRoute !== 'home') {
      if (settingsBackRef.current?.()) return;
      const prev = settingsStack.current.pop();
      if (prev) {
        const page = typeof document !== 'undefined' ? document.querySelector<HTMLElement>('.panel-page') : null;
        if (page) page.scrollTop = 0;
        setSettingsRoute(prev.route); setSettingsFocus(prev.focusId);
        return;
      }
      openSettingsRoute('home');
      return;
    }
    dismissPanel();
  }, [panel, settingsRoute, dismissPanel, openSettingsRoute]);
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
        const result = await bridge.invoke(action, payload);
        if (currentTabId.current === origin) setActionError(null);
        return result;
      } catch (error) {
        if (currentTabId.current === origin)
          setActionError(error instanceof Error ? error.message : "操作未完成，请重试");
        return undefined;
      }
    },
    [],
  );
  useEffect(() => {
    let alive = true;
    let receivedSnapshot = false;
    bridge
      .invoke("snapshot")
      .then((data) => {
        if (alive && !receivedSnapshot && data && typeof data === "object" && "tabs" in data)
          setState((previous) => normalizeSnapshot(data as Snapshot, previous));
      })
      .catch((error) => { if (alive && !receivedSnapshot) setActionError(String(error)); });
    const unsubscribe = bridge.onEvent((event) => {
      if (!alive) return;
      if (event.type === "snapshot") {
        // A late initial reply must not reinstate a tab that a newer push removed.
        receivedSnapshot = true;
        setState((previous) => normalizeSnapshot(event.data, previous));
      } else if (event.type === "downloads") {
        // 下载进度只替换下载列表，其余数组与对象保持原引用，搜索联想不必重算。
        const downloads = Array.isArray(event.data) ? event.data : [];
        setState((previous) => ({ ...previous, downloads }));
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
          else if (overlayRef.current === 'panel') goBackFromPanel();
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
  }, [notify, goBackFromPanel]);
  useEffect(() => {
    if (!toast) return;
    const t = setTimeout(() => setToast(null), 4200);
    return () => clearTimeout(t);
  }, [toast]);
  useLayoutEffect(() => { overlayRef.current = overlay; }, [overlay]);
  useLayoutEffect(() => {
    currentTabId.current = state.activeId;
    setToast(previous => previous?.tabId === null ? previous : null);
    setActionError(null);
    setSearch("");
    setDownloadUrl("");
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
        else goBackFromPanel();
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
  }, [invoke, active, home, finding, openFind, state, goBackFromPanel]);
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
  const customizeHome = () => {
    if (!home) navigate('mica://newtab');
    else { setPanel(null); setDrawer(false); }
    setStartAutoEdit(true);
  };
  const switchTo = async (item: import('./library').Suggestion) => {
    if (item.tabId && await invoke('switchTab', {id:item.tabId, expectedUrl:item.url, tabId:state.activeId}) !== undefined) showTab();
  };
  const newTab = async () => {
    if ((await invoke("newTab")) !== undefined) { setPanel(null); setDrawer(false); }
  };
  const openPanel = (next: Panel, tab?: 'visits' | 'queries', route?: SettingsRoute) => {
    addressRef.current?.blur();
    if (next === 'history') setHistoryTab(tab ?? 'visits');
    if (next === 'settings') { setSettingsRoute(route ?? 'home'); setSettingsFocus(''); settingsStack.current = []; }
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
    if (next === 'settings') { setSettingsRoute('home'); setSettingsFocus(''); settingsStack.current = []; }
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
          {/* 手机顶栏（≤600px）：菜单 → 地址 → 刷新／停止，其余入口在抽屉里。仅 Android 渲染，桌面不出现第二个刷新键。 */}
          {android && <div className="phone-reload">{reloadButton("phone-reload")}</div>}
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

        {actionError && (
          <div className="action-error" data-testid="action-error">
            <Notice
              tone="error"
              title="操作未完成"
              actions={<Button variant="ghost" onClick={() => setActionError(null)}>关闭</Button>}
            >
              {actionError}
            </Notice>
          </div>
        )}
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
              icons={icons} onEditing={setStartEditing} openCustomize={startAutoEdit} onCustomizeOpened={() => setStartAutoEdit(false)} />
          )}
          {!home && !panel && active?.error && pageErrorCause && (
            <OfflineBanner
              cause={pageErrorCause}
              onRetry={() => void invoke("reload")}
            />
          )}
          {!home && !panel && (
            <SlowLoadProgress
              loading={pageLoading}
              onStop={() => {
                if (active) void invoke("reload", { tabId: active.id, expectedUrl: active.url, stop: true });
              }}
            />
          )}
          {!home && !panel && active?.error && (
            <div className="page-error">
              <ErrorState
                reason={active.error}
                cause={pageErrorCause}
                onRetry={() => void invoke("reload")}
                secondaryAction={
                  <Button variant="ghost" onClick={() => openPanel("proxy")}>检查连接设置</Button>
                }
              />
            </div>
          )}
          {panel && (
            <div className="panel-page" data-testid="panel-page">
              <PanelHeader
                title={panel === 'settings' ? (settingsRoute === 'home' ? titles.settings : SETTINGS_GROUP_TITLES[settingsRoute]) : titles[panel]}
                android={android}
                onClose={dismissPanel}
                onBack={panel === 'settings' && settingsRoute !== 'home' ? goBackFromPanel : undefined}
              />
              {panel === "tabs" && <TabOverview state={state} icons={icons} invoke={invoke} onShowTab={showTab} onPrivate={requestPrivate} />}
              {panel === "tools" && active && <PageTools key={documentKey} state={state} tab={active} invoke={invoke}
                openFind={openFind} back={showTab} clearIcon={clearIcon} />}
              {panel === "privacy" && (
                <PrivacyPanel key={state.activeId} state={state} host={site} openPrivate={openPrivate} invoke={invoke} back={dismissPanel} />
              )}
              {panel === "downloads" && (() => {
                const running = state.downloads.filter((item) => item.status !== "completed");
                const finished = state.downloads.filter((item) => item.status === "completed");
                const form = (
                  <form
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
                    <div className="input-icon"><Link2 size={19} /></div>
                    <input type="url" required placeholder="粘贴下载链接（https://…）" aria-label="下载链接" value={downloadUrl}
                      onChange={(event) => setDownloadUrl(event.target.value)} />
                    <button className="primary" disabled={!!busy} type="submit"><Plus size={16} /><span>新建下载</span></button>
                  </form>
                );
                const itemRow = (item: Snapshot["downloads"][number]) => (
                  <article className={`download-item${selectedDownloads.includes(item.id) ? " selected" : ""}`} key={item.id}>
                    <label className="download-check">
                      <input type="checkbox" aria-label={`选择 ${item.name}`} checked={selectedDownloads.includes(item.id)} onChange={() => toggleDownload(item.id)} />
                    </label>
                    <div className="file-icon"><DownloadIcon size={23} /></div>
                    <div className="download-info">
                      <div className="download-name">
                        <strong>{item.name}</strong>
                        <span>
                          {item.status === "completed" ? "已完成"
                            : item.status === "paused" ? (state.platform === "android" && !item.error ? "已暂停 · 系统限制后台下载，回到 Mica 后可继续" : "已暂停")
                            : item.status === "failed" ? "失败"
                            : item.status === "queued" ? "等待中"
                            : `${bytes(item.speed)}/s`}
                        </span>
                      </div>
                      <div className="progress"><i style={{ width: `${item.total ? Math.min(100, (item.received / item.total) * 100) : 0}%` }} /></div>
                      <SpeedChart samples={item.samples} />
                      <div className="download-meta">
                        <span>{bytes(item.received)}{item.total ? ` / ${bytes(item.total)}` : ""}</span>
                        <span>{item.connections} 个连接{item.error ? ` · ${item.error}` : ""}</span>
                      </div>
                    </div>
                    <div className="download-actions">
                      {item.status === "completed" ? (
                        <IconButton label="打开文件" onClick={() => void invoke("openDownload", { id: item.id })}><FolderOpen size={18} /></IconButton>
                      ) : item.status === "failed" ? (
                        <IconButton label="重试下载" testId={`retry-download-${item.id}`} onClick={() => void invoke("downloadAction", { id: item.id, command: "retry" })}><RefreshCw size={17} /></IconButton>
                      ) : (
                        <IconButton label={item.status === "paused" ? "继续" : "暂停"} onClick={() => void invoke("downloadAction", { id: item.id, command: item.status === "paused" ? "resume" : "pause" })}>
                          {item.status === "paused" ? <Play size={17} /> : <Pause size={17} />}
                        </IconButton>
                      )}
                      <IconButton label={item.status === "completed" ? "移除任务（保留已完成文件）" : "取消任务"}
                        onClick={() => void invoke("downloadAction", { id: item.id, command: "remove" })}><X size={16} /></IconButton>
                    </div>
                  </article>
                );
                if (!state.downloads.length) return (
                  <div className="downloads-empty" data-testid="downloads-empty">
                    <p className="downloads-lead">粘贴文件链接，保存到本机下载目录。</p>
                    {privateMode ? <p className="panel-description">无痕页不能新建下载，请切换到普通标签页。</p> : form}
                    <div className="downloads-empty-actions">
                      <button className="subtle" data-testid="open-download-folder" onClick={() => void invoke("openFolder")}><FolderOpen size={15} />打开下载文件夹</button>
                    </div>
                    <p className="downloads-note">下载时需保持应用运行；Android 退到后台时系统可能暂停任务，回到前台后可继续。</p>
                  </div>
                );
                return (
                  <>
                    <div className="panel-intro">
                      <p>Range 分段并行，不支持时自动回退单连接。</p>
                      <span className="pill">{state.settings.connections} 连接／任务 · {limitLabel(downloadLimit)}</span>
                    </div>
                    {privateMode ? <p className="panel-description">无痕页不能新建下载，请切换到普通标签页。下方是普通下载记录。</p> : form}
                    <div className="section-heading">
                      <h2>进行中 <span>{running.length.toString().padStart(2, "0")}</span></h2>
                      <button onClick={() => void invoke("openFolder")}><FolderOpen size={15} />下载文件夹</button>
                    </div>
                    <div className="download-controls" data-testid="download-controls">
                      <label className="download-select-all">
                        <input
                          type="checkbox"
                          aria-label="全选下载任务"
                          checked={chosenDownloads.length === state.downloads.length}
                          ref={(element) => {
                            if (element)
                              element.indeterminate = chosenDownloads.length > 0 && chosenDownloads.length < state.downloads.length;
                          }}
                          onChange={(event) => setSelectedDownloads(event.target.checked ? state.downloads.map((item) => item.id) : [])}
                        />
                        <span>{chosenDownloads.length ? `已选 ${chosenDownloads.length} / ${state.downloads.length}` : "全选"}</span>
                      </label>
                      <div className="download-batch" role="group" aria-label="批量操作">
                        <button type="button" className="subtle" data-testid="batch-pause" disabled={!chosenDownloads.some((item) => ["queued", "downloading"].includes(item.status))} onClick={() => void batchDownloads("pause")}><Pause size={14} />暂停</button>
                        <button type="button" className="subtle" data-testid="batch-resume" disabled={!chosenDownloads.some((item) => item.status === "paused")} onClick={() => void batchDownloads("resume")}><Play size={14} />继续</button>
                        <button type="button" className="subtle" data-testid="batch-retry" disabled={!chosenDownloads.some((item) => item.status === "failed")} onClick={() => void batchDownloads("retry")}><RefreshCw size={14} />重试</button>
                        <button type="button" className="subtle" data-testid="batch-remove-completed" disabled={!chosenDownloads.some((item) => item.status === "completed")} onClick={() => void batchDownloads("removeCompleted")}><Trash2 size={14} />清理已完成</button>
                      </div>
                    </div>
                    {running.length > 0 && <div className="download-list download-list-running" data-testid="download-running">{running.map(itemRow)}</div>}
                    {finished.length > 0 && <>
                      <h3 className="download-group-title" data-testid="download-finished">已完成 <span>{finished.length.toString().padStart(2, "0")}</span></h3>
                      <div className="download-list download-list-finished">{finished.map(itemRow)}</div>
                    </>}
                    <details className="download-advanced" data-testid="download-advanced">
                      <summary>下载设置<span>{state.settings.connections} 连接／任务 · {limitLabel(downloadLimit)}</span></summary>
                      <div className="download-limit">
                        <span>整体限速</span>
                        <select aria-label="整体下载限速" data-testid="download-limit" value={downloadLimit}
                          onChange={(event) => void invoke("settings", { downloadLimit: Number(event.target.value) })}>
                          {DOWNLOAD_LIMITS.map((value) => <option key={value} value={value}>{limitLabel(value)}</option>)}
                        </select>
                        <span className="download-advanced-hint">连接数在「偏好设置 → 每个任务的下载连接数」调整。</span>
                      </div>
                    </details>
                    <div className="info-note">
                      <Info size={16} />
                      <span>文件保存到本机下载目录。下载时需保持应用运行；Android 后台保活将在后续版本增强。</span>
                    </div>
                  </>
                );
              })()}
              {panel === "proxy" && (() => {
                const connected = state.proxy.enabled;
                const profiles = state.profiles;
                const activeProfile = profiles.find((profile) => profile.id === state.proxy.profileId);
                const targetProfile = activeProfile ?? profiles[0];
                const form = (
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
                      <input required maxLength={60} value={profileName} onChange={(event) => setProfileName(event.target.value)} />
                    </label>
                    <label>
                      订阅地址
                      <input type="url" autoComplete="off" placeholder="https://…（仅保存在本机，不上传）" value={profileUrl}
                        onChange={(event) => setProfileUrl(event.target.value)} />
                    </label>
                    <details>
                      <summary>或者，粘贴 Clash YAML</summary>
                      <textarea aria-label="Clash YAML 配置" rows={5} placeholder={"proxies:\n  - name: 我的节点\n    type: …"}
                        value={profileYaml} onChange={(event) => setProfileYaml(event.target.value)} />
                    </details>
                    <div className="form-actions">
                      <span><LockKeyhole size={13} />不读取订阅中的脚本、DNS、TUN 与外部规则</span>
                      <button className="primary" disabled={!!busy || (!profileUrl.trim() && !profileYaml.trim())}>
                        {busy === "profile" ? <LoaderCircle size={16} className="spin" /> : <Plus size={16} />}
                        导入订阅
                      </button>
                    </div>
                  </form>
                );
                return (
                  <>
                    <div className={`proxy-status ${connected ? "is-connected" : ""}`} data-testid="proxy-status">
                      <div className="proxy-mark"><Globe2 size={32} /></div>
                      <div>
                        <h2>{connected ? "已连接" : "未连接"}</h2>
                        <p>{connected ? `当前节点：${state.proxy.node || "Mica"}`
                          : profiles.length ? `已有 ${profiles.length} 个订阅，点击下方订阅的「连接」即可启用浏览器内代理。`
                          : "导入 Clash YAML 订阅，即可启用浏览器内代理。"}</p>
                        <span><i className={connected ? "online" : ""} />{state.proxy.status} · {state.proxy.coreAvailable ? "mihomo 内核就绪" : "当前构建未包含内核"}</span>
                      </div>
                      {connected ? (
                        <button className="primary" data-testid="proxy-disconnect" disabled={!!busy}
                          onClick={() => void run("disconnect", async () => { await invoke("disconnectProxy"); })}>断开连接</button>
                      ) : profiles.length > 0 && targetProfile ? (
                        <button className="primary" data-testid="proxy-connect" disabled={!!busy}
                          onClick={() => void run("connect", async () => { await invoke("connectProxy", { id: targetProfile.id }); })}>
                          {busy === "connect" ? <LoaderCircle size={15} className="spin" /> : <Zap size={15} />}连接
                        </button>
                      ) : (
                        <button className="primary" data-testid="proxy-import-toggle" aria-expanded={proxyFormOpen}
                          onClick={() => setProxyFormOpen(v => !v)}><Plus size={16} />{proxyFormOpen ? "收起导入" : "导入订阅"}</button>
                      )}
                    </div>
                    {connected && activeProfile && activeProfile.nodes.length > 0 && (
                      <div className="proxy-node-bar">
                        <label className="node-select">当前节点
                          <select aria-label="切换节点" value={state.proxy.node} onChange={(event) => void invoke("selectNode", { node: event.target.value })}>
                            {activeProfile.nodes.map((node) => <option key={node}>{node}</option>)}
                          </select>
                        </label>
                      </div>
                    )}
                    {profiles.length === 0 ? (
                      proxyFormOpen ? <div className="settings-card proxy-form-card">{form}</div> : null
                    ) : (
                      <>
                        <div className="section-heading">
                          <h2>我的订阅 <span>{profiles.length.toString().padStart(2, "0")}</span></h2>
                          <span className="muted">仅浏览器生效</span>
                        </div>
                        {profiles.map((profile) => (
                          <div className="profile-card" key={profile.id}>
                            <div className="profile-heading">
                              <div>
                                <h3>{profile.name}</h3>
                                <p>
                                  {profile.count} 个节点 · 更新于 {date(profile.updated)}
                                  {!!profile.excludedUnsafeTls && (<> · 已排除 {profile.excludedUnsafeTls} 个不安全证书配置节点</>)}
                                </p>
                              </div>
                              <div className="profile-actions">
                                <button className="primary" disabled={!!busy || (state.proxy.profileId === profile.id && state.proxy.enabled)}
                                  onClick={() => void run("connect", async () => { await invoke("connectProxy", { id: profile.id }); })}>
                                  {busy === "connect" ? <LoaderCircle size={15} className="spin" /> : <Zap size={15} />}
                                  {state.proxy.profileId === profile.id && state.proxy.enabled ? "已连接" : "连接"}
                                </button>
                                <IconButton label="删除订阅" onClick={() => { if (confirm("删除此订阅？")) void invoke("removeProfile", { id: profile.id }); }}>
                                  <Trash2 size={16} />
                                </IconButton>
                              </div>
                            </div>
                          </div>
                        ))}
                        <details className="settings-card proxy-add" data-testid="proxy-add">
                          <summary>添加订阅<span className="muted">HTTPS Clash 订阅，或粘贴 YAML</span></summary>
                          {form}
                        </details>
                      </>
                    )}
                    <div className="info-note">
                      <Info size={16} />
                      <span>不修改系统代理，不接管其他 App。不保证 WebRTC／UDP 匿名性；这不是 VPN，也不是匿名浏览器。</span>
                    </div>
                  </>
                );
              })()}
              {(panel === "bookmarks" || panel === "history") && (
                <LibraryPanel key={`${panel}:${state.activeId}`} kind={panel} state={state}
                  readOnly={privateMode} navigate={navigate} invoke={invoke}
                  historyTab={historyTab} onHistoryTab={setHistoryTab}
                  watch={panel === "history" && !privateMode ? {
                    count: watch.rows.length, enabled: watch.enabled,
                    node: <WatchPanel watch={watch} open={row => {
                      watch.continueAt(row);
                      if (row.url === active?.url && !active.error) showTab(); else navigate(row.url);
                    }} />,
                  } : undefined}
                  canBookmarkCurrent={!privateMode && !!active && !home && !bookmarked && /^https?:\/\//i.test(active.url)}
                  onBookmarkCurrent={() => { if (active && !home) void invoke("bookmark", { url: active.url, tabId: state.activeId }); }} />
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
                <SettingsPanel
                  state={state}
                  invoke={invoke}
                  invokeRaw={bridge.invoke}
                  route={settingsRoute}
                  query={settingsQuery}
                  focusId={settingsFocus}
                  privateMode={privateMode}
                  watch={{ rows: watch.rows.length, enabled: watch.enabled, settings: watch.settings }}
                  isPreview={isPreview}
                  backRef={settingsBackRef}
                  onRoute={openSettingsRoute}
                  onQuery={setSettingsQuery}
                  onOpenPanel={(next) => openPanel(next)}
                  onOpenPrivate={openPrivate}
                  onCustomizeHome={customizeHome}
                  inspectable={inspectablePage}
                  debugBlocked={debugBlocked}
                  hasPrivateTabs={hasPrivateTabs}
                />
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
