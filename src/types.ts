export type Tab = {
  id: string;
  title: string;
  url: string;
  loading?: boolean;
  isPrivate?: boolean;
  pinned?: boolean;
  sleeping?: boolean;
  audible?: boolean;
  muted?: boolean;
  zoom?: number;
  desktopMode?: boolean;
  mediaPermission?: 'ask' | 'allow' | 'block' | 'denied';
  documentRevision?: number;
  blockedCount?: number;
  pausedHost?: string;
  canGoBack?: boolean;
  canGoForward?: boolean;
  scriptCommands?: { id: string; caption: string }[];
  error?: string;
};
export type Download = {
  id: string;
  name: string;
  url: string;
  total: number;
  received: number;
  speed: number;
  connections: number;
  status: "queued" | "downloading" | "paused" | "completed" | "failed";
  error?: string;
  path?: string;
  samples?: number[];
};
export type Bookmark = { title: string; url: string; time: number; folder?: string; visits?: number };
export type SearchQuery = { text: string; time: number };
export type CredentialMeta = { id: string; label: string; url: string; host: string; username: string; note: string; updated: number };
export type Profile = {
  id: string;
  name: string;
  count: number;
  updated: number;
  nodes: string[];
  selected?: string;
  excludedUnsafeTls?: number;
};
export type UserScriptMetadata = {
  name: string;
  version: string;
  description: string;
  matches: string[];
  excludeMatches: string[];
  requires: string[];
  grants: string[];
  runAt: string;
};
export type UserScriptSummary = UserScriptMetadata & {
  id: string;
  enabled: boolean;
};
export type BuildInfo = { schemaVersion: 1; version: string; id: string; builtAt: string;
  sourceSha256: string; channel: 'local' | 'dev' | 'stable' };
export type RuntimeInfo = { applicationId: string; engine: 'Chromium' | 'WebView'; engineVersion: string; electron?: string };
export type Snapshot = {
  platform: "windows" | "android" | "preview";
  version: string;
  build?: BuildInfo | null;
  runtime?: RuntimeInfo;
  downloadCapabilities?: { maxItems: number; maxBatch: number; commands: ('pause' | 'resume' | 'retry' | 'removeCompleted')[] };
  privateAvailable: boolean;
  adBlock: { enabled: boolean; custom: string[]; allow: string[]; builtIn: number };
  tabs: Tab[];
  activeId: string;
  canReopen?: boolean;
  siteClearAvailable?: boolean;
  viewportRevision?: number;
  privateExitPending?: boolean;
  bookmarkRevision: number;
  historyRevision: number;
  searchQueryRevision: number;
  credentialRevision: number;
  credentialsLocked: boolean;
  bookmarks: Bookmark[];
  history: Bookmark[];
  searchQueries: SearchQuery[];
  credentials: CredentialMeta[];
  downloads: Download[];
  profiles: Profile[];
  scripts: UserScriptSummary[];
  proxy: {
    enabled: boolean;
    status: string;
    profileId?: string;
    node?: string;
    coreAvailable: boolean;
    webRtcPolicy?: "disable_non_proxied_udp";
    blocked?: boolean;
    connecting?: boolean;
    secureDns?: boolean;
    killSwitch?: boolean;
    dnsProtection?: boolean;
  };
  settings: {
    theme: "light" | "dark" | "system";
    connections: number;
    searchEngine: string;
    restoreSession: boolean;
    bookmarkBar?: boolean;
    credentialHints?: boolean;
    developerMode: boolean;
    webDebugging: boolean;
    edgeSwipe?: boolean;
    autoHide?: boolean;
    downloadLimit?: number;
    searchTemplate?: string;
    dns?: string;
    autoSleep?: boolean;
    autoSleepMinutes?: number;
    sleepAllow?: string[];
  };
};
export type NativeEvent =
  | { type: "snapshot"; data: Snapshot }
  // 下载进度等只影响下载列表的变更走增量事件，不再重发整份浏览快照。
  | { type: "downloads"; data: Download[] }
  | { type: 'siteIcon'; tabId: string; documentRevision: number; url: string; icon: string }
  | ({ tabId: string; viewportRevision: number; documentRevision: number } &
      ({ type: 'bars'; hidden: boolean } | { type: 'immersive'; enabled: boolean }))
  | { type: "toast"; message: string; global?: boolean }
  | { type: "findResult"; tabId: string; token: string; active: number; total: number }
  | { type: "ui"; command: "find" | "focusAddress" | "downloads" | "scripts" | "history" | "bookmarks" | "translate" | "translateSelection" | "backOverlay" | "escape" | "showTab" };
export interface NativeBridge {
  invoke(action: string, payload?: Record<string, unknown>): Promise<unknown>;
  onEvent(listener: (event: NativeEvent) => void): () => void;
}
declare global {
  interface Window {
    mica?: NativeBridge;
    micaReceive?: (
      message:
        | string
        | NativeEvent
        | { requestId: string; result?: unknown; error?: string },
    ) => void;
    MicaAndroid?: { postMessage(message: string): void };
  }
}
