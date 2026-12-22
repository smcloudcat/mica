export type Tab = {
  id: string;
  title: string;
  url: string;
  loading?: boolean;
  canGoBack?: boolean;
  canGoForward?: boolean;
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
};
export type Bookmark = { title: string; url: string; time: number };
export type Profile = {
  id: string;
  name: string;
  count: number;
  updated: number;
  nodes: string[];
  excludedUnsafeTls?: number;
};
export type Snapshot = {
  platform: "windows" | "android" | "preview";
  version: string;
  tabs: Tab[];
  activeId: string;
  bookmarks: Bookmark[];
  history: Bookmark[];
  downloads: Download[];
  profiles: Profile[];
  proxy: {
    enabled: boolean;
    status: string;
    profileId?: string;
    node?: string;
    coreAvailable: boolean;
  };
  settings: {
    theme: "light" | "dark" | "system";
    connections: number;
    searchEngine: string;
    restoreSession: boolean;
  };
};
export type NativeEvent =
  | { type: "snapshot"; data: Snapshot }
  | { type: "toast"; message: string }
  | { type: "ui"; command: "focusAddress" | "downloads" | "escape" };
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
