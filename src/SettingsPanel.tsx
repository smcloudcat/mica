import { useEffect, useRef, useState, type MutableRefObject, type ReactNode } from 'react';
import {
  ArrowDownToLine,
  ArrowUpRight,
  BookOpen,
  Check,
  ChevronRight,
  CircleHelp,
  Clapperboard,
  Code2,
  Copy,
  ExternalLink,
  FolderOpen,
  Globe2,
  KeyRound,
  LoaderCircle,
  Moon,
  Palette,
  Puzzle,
  RefreshCw,
  Search,
  Settings2,
  Shield,
  SlidersHorizontal,
  Sun,
  VenetianMask,
  X,
} from 'lucide-react';
import type { Snapshot } from './types';
import { MobileSettings } from './Appearance';
import BackupSettings from './BackupSettings';
import MicaMark from './MicaMark';
import { DOWNLOAD_LIMITS, limitLabel } from './download-limits';
import {
  isWallpaperImage, presets as wallpaperPresets, readStartSettings, saveStartSettings,
  type Preset, type StartSettings,
} from './start-settings';

export type SettingsGroupId = 'appearance' | 'browsing' | 'privacy' | 'network' | 'migration' | 'advanced';
export type SettingsRoute = 'home' | SettingsGroupId | 'about';
export type SettingsOpenPanel = 'privacy' | 'credentials' | 'scripts' | 'proxy' | 'bookmarks';
export type ReleaseChannel = 'stable' | 'dev' | 'preview' | 'local';
type SettingsInvoke = (action: string, payload?: Record<string, unknown>) => Promise<unknown>;
type UpdateInfo = { available: boolean; version?: string; url?: string; notes?: string; message?: string };

export const CHANNEL_LABELS: Record<ReleaseChannel, string> = { stable: '稳定', dev: '开发', preview: '预览', local: '本地构建' };

export function releaseChannel(state: Snapshot, preview: boolean): ReleaseChannel {
  if (preview || state.platform === 'preview') return 'preview';
  if (/-dev\b|-beta\b/i.test(state.version)) return 'dev';
  return state.build?.channel === 'stable' ? 'stable' : state.build?.channel === 'dev' ? 'dev' : 'local';
}

type GroupDef = { id: SettingsGroupId; title: string; blurb: string; icon: ReactNode; keywords: string[] };

const GROUP_DEFS: GroupDef[] = [
  {
    id: 'appearance', title: '外观与首页', blurb: '主题、壁纸、布局、快捷网站、手势',
    icon: <Sun size={20} />, keywords: ['外观', '主题', '壁纸', '布局', '快捷网站', '手势', '首页'],
  },
  {
    id: 'browsing', title: '搜索与浏览', blurb: '搜索引擎、恢复标签页、继续观看、自动休眠',
    icon: <Search size={20} />, keywords: ['搜索', '引擎', '会话', '恢复', '标签页', '休眠', '观看', '浏览'],
  },
  {
    id: 'privacy', title: '隐私与权限', blurb: '广告拦截、无痕浏览、密码本',
    icon: <Shield size={20} />, keywords: ['隐私', '广告', '拦截', '无痕', '密码本', '权限'],
  },
  {
    id: 'network', title: '下载与网络', blurb: '下载目录、连接数、限速、DNS、订阅',
    icon: <ArrowDownToLine size={20} />, keywords: ['下载', '网络', '限速', '连接数', '订阅', '代理', '目录', '连接'],
  },
  {
    id: 'migration', title: '数据与迁移', blurb: '导出备份、恢复数据、书签导入导出',
    icon: <Clapperboard size={20} />, keywords: ['数据', '迁移', '备份', '恢复', '导出', '导入'],
  },
  {
    id: 'advanced', title: '高级与关于', blurb: '脚本、开发者模式、版本、许可',
    icon: <Puzzle size={20} />, keywords: ['高级', '关于', '脚本', '插件', '开发者', '版本', '更新', '许可'],
  },
];

export const SETTINGS_GROUP_TITLES: Record<Exclude<SettingsRoute, 'home'>, string> = {
  appearance: '外观与首页',
  browsing: '搜索与浏览',
  privacy: '隐私与权限',
  network: '下载与网络',
  migration: '数据与迁移',
  advanced: '高级与关于',
  about: '关于与版本',
};

export type SettingsEntry = {
  id: string;
  group: SettingsGroupId;
  title: string;
  hint: string;
  keywords: string[];
  androidOnly?: boolean;
  panel?: SettingsOpenPanel;
  route?: SettingsRoute;
};

/** 设置搜索登记表：同义词写进 keywords，结果可直达分组内对应行（data-setting-id 与 id 相同）。 */
export const SETTINGS_ENTRIES: SettingsEntry[] = [
  {
    id: 'theme', group: 'appearance', title: '界面主题', hint: '日间／夜间／跟随系统',
    keywords: ['主题', '夜间', '深色', '暗色', '日间', '浅色', '亮色', '跟随系统', '外观', 'dark', 'night', 'light', 'theme'],
  },
  {
    id: 'bookmark-bar', group: 'appearance', title: '显示收藏栏', hint: '地址栏下方的收藏网站与文件夹',
    keywords: ['收藏', '书签', '收藏栏', '书签栏', '快捷', 'bookmark', 'chrome'],
  },
  {
    id: 'start-wallpaper', group: 'appearance', title: '首页壁纸', hint: '远山／潮汐／星夜／本地图片',
    keywords: ['壁纸', '背景', '首页', '山景', '远山', '潮汐', '星夜', '本地图片', 'wallpaper'],
  },
  {
    id: 'start-layout', group: 'appearance', title: '首页布局', hint: '标准／紧凑',
    keywords: ['布局', '首页', '紧凑', '标准', 'layout'],
  },
  {
    id: 'start-links', group: 'appearance', title: '快捷网站', hint: '首页快捷入口（最多 12 个）',
    keywords: ['快捷', '网站', '首页', '链接', '入口', 'shortcut'],
  },
  {
    id: 'mobile-autohide', group: 'appearance', title: '滚动时收起底栏', hint: 'Android 手势与底栏', androidOnly: true,
    keywords: ['底栏', '收起', '滚动', '手势', 'android', '导航'],
  },
  {
    id: 'mobile-edgeswipe', group: 'appearance', title: '边缘滑动前进或后退', hint: 'Android 手势', androidOnly: true,
    keywords: ['边缘', '滑动', '手势', '前进', '后退', 'android'],
  },
  {
    id: 'search-engine', group: 'browsing', title: '默认搜索引擎', hint: 'Bing／DuckDuckGo／自定义模板',
    keywords: ['搜索', '引擎', '必应', 'bing', 'duckduckgo', '自定义', '模板', 'search'],
  },
  {
    id: 'restore-session', group: 'browsing', title: '恢复上次的标签页', hint: '启动时继续上次会话',
    keywords: ['恢复', '标签页', '会话', '启动', '上次', 'session'],
  },
  {
    id: 'watch', group: 'browsing', title: '继续观看', hint: '记住普通网页视频播放进度',
    keywords: ['观看', '视频', '续播', '播放', '进度', 'watch'],
  },
  {
    id: 'auto-sleep', group: 'browsing', title: '自动休眠后台标签页', hint: '离开后释放内存，可设白名单',
    keywords: ['休眠', '内存', '后台', '白名单', '自动', 'sleep'],
  },
  {
    id: 'privacy-adblock', group: 'privacy', title: '广告拦截与站点规则', hint: '自定义规则、白名单与无痕',
    keywords: ['广告', '拦截', '隐私', '规则', '白名单', '无痕', 'adblock'],
  },
  {
    id: 'private-mode', group: 'privacy', title: '无痕浏览', hint: '不记入历史，关闭后清理站点数据',
    keywords: ['无痕', '隐私', 'private', 'incognito'],
  },
  {
    id: 'credentials', group: 'privacy', title: '密码本', hint: '本地加密保存与表单填充', panel: 'credentials',
    keywords: ['密码', '密码本', '凭据', '填充', '账号', '口令', 'vault', 'password'],
  },
  {
    id: 'download-folder', group: 'network', title: '下载文件夹', hint: '打开本机下载目录',
    keywords: ['下载', '目录', '文件夹', '保存位置', 'folder'],
  },
  {
    id: 'download-connections', group: 'network', title: '每个任务的下载连接数', hint: '2／4／8／16 个连接',
    keywords: ['下载', '连接数', '并发', '线程', 'connections'],
  },
  {
    id: 'download-limit', group: 'network', title: '整体下载限速', hint: '限制所有任务合计速度',
    keywords: ['限速', '速度', '下载', 'limit'],
  },
  {
    id: 'dns', group: 'network', title: '自定义 DNS', hint: '系统默认或加密 DNS；启用前实测解析',
    keywords: ['dns', '域名', '解析', '加密', '网络', '阿里', '腾讯', 'cloudflare', 'doh'],
  },
  {
    id: 'proxy', group: 'network', title: '连接与订阅', hint: '订阅、节点与连接状态', panel: 'proxy',
    keywords: ['连接', '订阅', '代理', '节点', 'clash', 'proxy', '匿名性自检', '断线保护', 'DNS 防泄漏', 'WebRTC'],
  },
  {
    id: 'export-backup', group: 'migration', title: '导出备份', hint: '普通 JSON（不含密码本）或加密完整备份',
    keywords: ['导出', '备份', '迁移', '加密', 'json', '数据', 'export', 'backup'],
  },
  {
    id: 'restore-backup', group: 'migration', title: '恢复数据', hint: '选择文件 → 预览差异 → 回执',
    keywords: ['恢复', '导入', '迁移', '备份', '还原', '数据', 'restore', 'import'],
  },
  {
    id: 'bookmarks-io', group: 'migration', title: '我的收藏与书签导入导出', hint: '管理收藏、导入书签、导出全部', panel: 'bookmarks',
    keywords: ['书签', '收藏', '导入', '导出', 'bookmark'],
  },
  {
    id: 'scripts', group: 'advanced', title: '插件与用户脚本', hint: '轻量页面脚本；导入前审阅源码',
    keywords: ['脚本', '插件', '扩展', '用户脚本', 'userscript', 'script'],
  },
  {
    id: 'developer-mode', group: 'advanced', title: '开发者模式', hint: '本机诊断当前网页；默认关闭',
    keywords: ['开发者', '调试', 'devtools', '检查', 'usb', 'webview', 'developer'],
  },
  {
    id: 'about', group: 'advanced', title: '关于与版本', hint: '版本、渠道、检查更新、开源许可', route: 'about',
    keywords: ['关于', '版本', '更新', '渠道', '稳定', '开发', '预览', '许可', 'gpl', '开源', '检查更新', 'about', 'update'],
  },
];

const fold = (value: string) => value.normalize('NFKC').toLowerCase();

export function searchSettings(query: string, platform: string = 'windows'): SettingsEntry[] {
  const tokens = fold(query).split(/\s+/).filter(Boolean);
  if (!tokens.length) return [];
  return SETTINGS_ENTRIES.filter(entry => {
    if (entry.androidOnly && platform !== 'android') return false;
    const group = GROUP_DEFS.find(item => item.id === entry.group);
    const haystack = fold([entry.title, entry.hint, group?.title ?? '', ...entry.keywords].join(' '));
    return tokens.every(token => haystack.includes(token));
  });
}

function engineLabel(state: Snapshot) {
  const engine = state.settings.searchEngine;
  return engine === 'bing' ? 'Bing' : engine === 'duckduckgo' ? 'DuckDuckGo' : '自定义搜索';
}

export function groupSummary(id: SettingsGroupId, state: Snapshot, start: StartSettings, channel: ReleaseChannel): string {
  switch (id) {
    case 'appearance': {
      const theme = state.settings.theme === 'dark' ? '夜间' : state.settings.theme === 'light' ? '日间' : '跟随系统';
      const wallpaper = start.wallpaper.kind === 'custom' ? '本地图片' : wallpaperPresets[start.wallpaper.kind];
      return `${theme} · ${wallpaper}`;
    }
    case 'browsing':
      return `${engineLabel(state)} · 恢复${state.settings.restoreSession ? '开启' : '关闭'}`;
    case 'privacy':
      return `拦截${state.adBlock?.enabled ? '开' : '关'} · ${state.credentialsLocked ? '密码本已锁定' : `密码本 ${state.credentials?.length ?? 0} 条`}`;
    case 'network':
      return `${state.proxy?.blocked ? '已阻止直连' : state.proxy?.enabled ? '已连接' : '未连接'} · ${state.proxy?.secureDns ? '加密 DNS' : state.settings.dns ? '自定义 DNS' : '系统 DNS'}`;
    case 'migration':
      return '加密 / 普通 JSON';
    case 'advanced':
      return `v${state.version} · ${CHANNEL_LABELS[channel]}`;
  }
}

export type SettingsPanelProps = {
  state: Snapshot;
  invoke: SettingsInvoke;
  invokeRaw: SettingsInvoke;
  route: SettingsRoute;
  query: string;
  focusId: string;
  privateMode: boolean;
  watch: { rows: number; enabled: boolean; settings: (on: boolean) => void };
  isPreview?: boolean;
  backRef?: MutableRefObject<(() => boolean) | null>;
  onRoute: (route: SettingsRoute, focusId?: string) => void;
  onQuery: (query: string) => void;
  onOpenPanel: (panel: SettingsOpenPanel) => void;
  onOpenPrivate: () => void;
  onCustomizeHome: () => void;
  inspectable: boolean;
  debugBlocked: boolean;
  hasPrivateTabs: boolean;
};

export default function SettingsPanel(props: SettingsPanelProps) {
  const { state, route, invoke, invokeRaw, onRoute } = props;
  const channel = releaseChannel(state, props.isPreview === true);
  const [update, setUpdate] = useState<UpdateInfo | null>(null);
  const [checking, setChecking] = useState(false);
  async function checkUpdate() {
    if (checking) return;
    setChecking(true);
    try {
      const result = await invoke('checkUpdate');
      if (result) setUpdate(result as UpdateInfo);
    } finally { setChecking(false); }
  }
  // 从设置搜索进入分组后，滚动到对应行并短暂高亮。
  useEffect(() => {
    if (!props.focusId || typeof document === 'undefined') return;
    const node = document.querySelector<HTMLElement>(`[data-setting-id="${props.focusId}"]`);
    if (!node) return;
    node.scrollIntoView({ block: 'center', behavior: 'smooth' });
    node.classList.add('is-highlight');
    const timer = setTimeout(() => node.classList.remove('is-highlight'), 2400);
    return () => { clearTimeout(timer); node.classList.remove('is-highlight'); };
  }, [props.focusId, route]);

  return (
    <div className={`settings-panel settings-route-${route}`} data-testid="settings-panel" data-route={route}>
      {route === 'home' && <SettingsHome {...props} />}
      {route === 'appearance' && <AppearanceSection state={state} invoke={invoke} onCustomizeHome={props.onCustomizeHome} />}
      {route === 'browsing' && <BrowsingSection state={state} invoke={invoke} watch={props.watch} />}
      {route === 'privacy' && <PrivacySection state={state} onOpenPanel={props.onOpenPanel} onOpenPrivate={props.onOpenPrivate} />}
      {route === 'network' && <NetworkSection state={state} invoke={invoke} invokeRaw={invokeRaw} onOpenPanel={props.onOpenPanel} />}
      {route === 'migration' && <MigrationSection state={state} invokeRaw={invokeRaw} readOnly={props.privateMode} backRef={props.backRef} />}
      {route === 'advanced' && (
        <AdvancedSection state={state} invoke={invoke} channel={channel} update={update} onOpenPanel={props.onOpenPanel}
          onRoute={onRoute} inspectable={props.inspectable} debugBlocked={props.debugBlocked} hasPrivateTabs={props.hasPrivateTabs} />
      )}
      {route === 'about' && (
        <AboutPage state={state} invoke={invoke} channel={channel} isPreview={props.isPreview === true}
          update={update} checking={checking} onCheckUpdate={checkUpdate} />
      )}
    </div>
  );
}

function SettingsHome(props: SettingsPanelProps) {
  const { state, query, onQuery, onRoute, onOpenPanel } = props;
  const [start] = useState<StartSettings>(() => readStartSettings());
  const channel = releaseChannel(state, props.isPreview === true);
  const trimmed = query.trim();
  const results = trimmed ? searchSettings(trimmed, state.platform) : [];
  const entryCount = SETTINGS_ENTRIES.filter(entry => state.platform === 'android' || !entry.androidOnly).length;
  return (
    <div className="settings-home" data-testid="settings-home">
      <p className="settings-home-lead">搜索设置，或按分组进入。共 {entryCount} 项设置与入口。</p>
      <div className="settings-search" role="search">
        <Search size={17} aria-hidden="true" />
        <input type="search" aria-label="搜索设置" data-testid="settings-search" placeholder="搜索设置：迁移、DNS、夜间…"
          value={query} autoComplete="off" spellCheck={false}
          onChange={event => onQuery(event.target.value)}
          onKeyDown={event => { if (event.key === 'Escape' && query) { event.stopPropagation(); onQuery(''); } }} />
        {query && (
          <button type="button" className="settings-search-clear" data-testid="settings-search-clear" aria-label="清空搜索" onClick={() => onQuery('')}>
            <X size={15} />
          </button>
        )}
      </div>
      {trimmed ? (
        results.length ? (
          <div className="settings-results" data-testid="settings-results">
            <div className="settings-results-head">
              <span>找到 {results.length} 项</span>
              <button type="button" className="subtle" data-testid="settings-results-clear" onClick={() => onQuery('')}>清空搜索</button>
            </div>
            {results.map(entry => {
              const group = GROUP_DEFS.find(item => item.id === entry.group)!;
              return (
                <button type="button" key={entry.id} className="settings-result" data-testid={`settings-result-${entry.id}`}
                  onClick={() => {
                    if (entry.panel) onOpenPanel(entry.panel);
                    else if (entry.route) onRoute(entry.route, entry.id);
                    else onRoute(entry.group, entry.id);
                  }}>
                  <span className="settings-result-icon" aria-hidden="true">{group.icon}</span>
                  <span className="settings-result-text">
                    <strong>{entry.title}</strong>
                    <small>{group.title} · {entry.hint}</small>
                  </span>
                  <ChevronRight size={15} aria-hidden="true" />
                </button>
              );
            })}
          </div>
        ) : (
          <div className="settings-empty" data-testid="settings-empty">
            <Search size={22} aria-hidden="true" />
            <strong>没有找到「{trimmed}」相关的设置</strong>
            <p>试试更短的关键词，或从六个分组里找。</p>
            <button type="button" className="subtle" data-testid="settings-empty-clear" onClick={() => onQuery('')}>清空搜索</button>
          </div>
        )
      ) : (
        <div className="settings-groups" data-testid="settings-groups">
          {GROUP_DEFS.map(group => (
            <button type="button" key={group.id} className="settings-group" data-testid={`settings-group-${group.id}`} onClick={() => onRoute(group.id)}>
              <span className="settings-group-icon" aria-hidden="true">{group.icon}</span>
              <span className="settings-group-text">
                <strong>{group.title}</strong>
                <small>{group.blurb}</small>
              </span>
              <em className="settings-group-summary">{groupSummary(group.id, state, start, channel)}</em>
              <ChevronRight size={16} className="settings-group-arrow" aria-hidden="true" />
            </button>
          ))}
        </div>
      )}
    </div>
  );
}

function AppearanceSection({ state, invoke, onCustomizeHome }: { state: Snapshot; invoke: SettingsInvoke; onCustomizeHome: () => void }) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="appearance">
      <p className="settings-section-lead">主题、首页外观，以及 Android 上的手势与底栏。</p>
      <div className="settings-card">
        <h3><Sun size={18} />外观与主题</h3>
        <div className="setting-row theme-setting-row" data-setting-id="theme">
          <div>
            <strong>界面主题</strong>
            <p>影响浏览器界面与支持配色偏好的网站，不强制所有网页变暗。</p>
          </div>
          <div className="segmented" role="group" aria-label="界面主题" data-testid="theme-options">
            {(["light", "dark", "system"] as const).map((theme, i) => (
              <button
                className={state.settings.theme === theme ? "active" : ""}
                key={theme}
                aria-pressed={state.settings.theme === theme}
                aria-label={["日间", "夜间", "跟随系统"][i]}
                data-testid={`theme-${theme}`}
                onClick={() => void invoke("settings", { theme })}
              >
                {[<Sun size={14} key="sun" />, <Moon size={14} key="moon" />, <Settings2 size={14} key="system" />][i]}
                {["日间", "夜间", "跟随系统"][i]}
              </button>
            ))}
          </div>
        </div>
        <div className="setting-row" data-setting-id="bookmark-bar">
          <div><strong>显示收藏栏</strong></div>
          <button type="button" role="switch" aria-label="显示收藏栏" data-testid="settings-bookmark-bar"
            aria-checked={state.settings.bookmarkBar !== false} className={`toggle ${state.settings.bookmarkBar !== false ? 'on' : ''}`}
            onClick={() => void invoke('settings', { bookmarkBar: state.settings.bookmarkBar === false })}><i /></button>
        </div>
        <StartSettingsRows state={state} invoke={invoke} onCustomizeHome={onCustomizeHome} />
      </div>
      {state.platform === 'android' && (
        <div className="settings-card">
          <h3><SlidersHorizontal size={18} />手势与底栏</h3>
          <MobileSettings state={state} invoke={invoke} />
        </div>
      )}
    </section>
  );
}

function StartSettingsRows({ state, invoke, onCustomizeHome }: { state: Snapshot; invoke: SettingsInvoke; onCustomizeHome: () => void }) {
  const [saved, setSaved] = useState<StartSettings>(() => readStartSettings());
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [picking, setPicking] = useState(false);
  const { layout, wallpaper, links } = saved;
  function commit(next: StartSettings) {
    try {
      const stored = saveStartSettings(next);
      setSaved(stored);
      setMessage('已保存首页设置。');
      setError('');
    } catch {
      setMessage('');
      setError('未能写入本机存储。更改未保存，请检查可用空间后重试。');
    }
  }
  async function pickWallpaper() {
    if (picking) return;
    setPicking(true); setMessage(''); setError('');
    try {
      const result = await invoke('pickWallpaper', { tabId: state.activeId });
      if (result === undefined || result === null) {
        if (state.platform === 'preview') setError('请在 Mica 应用中选择本地图片。');
        return;
      }
      if (!isWallpaperImage(result)) throw new Error();
      commit({ ...saved, wallpaper: { kind: 'custom', image: result } });
    } catch { setError('无法读取图片，请尝试其他图片。'); }
    finally { setPicking(false); }
  }
  return (
    <>
      <div className="setting-row setting-row-wrap" data-setting-id="start-wallpaper">
        <div>
          <strong>首页壁纸</strong>
          <p>勾选「首页快捷网站与壁纸」后，普通和加密备份都会包含壁纸图片。</p>
        </div>
        <div className="settings-choice-row" role="group" aria-label="首页壁纸">
          {(Object.keys(wallpaperPresets) as Preset[]).map(kind => (
            <button type="button" key={kind} className={`choice-button${wallpaper.kind === kind ? ' active' : ''}`}
              aria-pressed={wallpaper.kind === kind} data-testid={`settings-wallpaper-${kind}`}
              onClick={() => wallpaper.kind !== kind && commit({ ...saved, wallpaper: { kind } })}>{wallpaperPresets[kind]}</button>
          ))}
          <button type="button" className={`choice-button${wallpaper.kind === 'custom' ? ' active' : ''}`}
            aria-pressed={wallpaper.kind === 'custom'} data-testid="settings-wallpaper-custom" disabled={picking}
            onClick={() => void pickWallpaper()}>
            {picking ? '读取中…' : wallpaper.kind === 'custom' ? '更换图片' : '本地图片'}
          </button>
        </div>
      </div>
      <div className="setting-row setting-row-wrap" data-setting-id="start-layout">
        <div>
          <strong>首页布局</strong>
          <p>标准布局显示问候语与大标题；紧凑布局把搜索框上移。</p>
        </div>
        <div className="settings-choice-row" role="group" aria-label="首页布局">
          {([['standard', '标准'], ['compact', '紧凑']] as const).map(([value, text]) => (
            <button type="button" key={value} className={`choice-button${layout === value ? ' active' : ''}`}
              aria-pressed={layout === value} data-testid={`settings-layout-${value}`}
              onClick={() => layout !== value && commit({ ...saved, layout: value })}>{text}</button>
          ))}
        </div>
      </div>
      <div className="setting-row setting-row-wrap" data-setting-id="start-links">
        <div>
          <strong>快捷网站（{links.length} / 12）</strong>
          <p>{links.length ? links.map(link => link.name).join('、') : '还没有快捷网站，去首页添加常用入口。'}</p>
        </div>
        <button type="button" className="subtle" data-testid="settings-edit-home" onClick={onCustomizeHome}>
          在首页编辑<ChevronRight size={14} />
        </button>
      </div>
      {message && <p role="status" className="settings-inline-note is-ok">{message}</p>}
      {error && <p role="alert" className="settings-inline-note is-error">{error}</p>}
    </>
  );
}

function BrowsingSection({ state, invoke, watch }: { state: Snapshot; invoke: SettingsInvoke; watch: SettingsPanelProps['watch'] }) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="browsing">
      <p className="settings-section-lead">搜索引擎、启动会话、后台标签与视频续播。</p>
      <div className="settings-card">
        <h3><Search size={18} />搜索与启动</h3>
        <SearchSettings state={state} invoke={invoke} />
        <div className="setting-row" data-setting-id="restore-session">
          <div>
            <strong>恢复上次的标签页</strong>
            <p>下次启动，从离开的地方继续。</p>
          </div>
          <button
            role="switch"
            aria-checked={state.settings.restoreSession}
            aria-label="恢复上次的标签页"
            className={`toggle ${state.settings.restoreSession ? "on" : ""}`}
            onClick={() => void invoke("settings", { restoreSession: !state.settings.restoreSession })}
          ><i /></button>
        </div>
      </div>
      <div className="settings-card">
        <h3><Clapperboard size={18} />后台与视频</h3>
        <SleepSettings state={state} invoke={invoke} />
        <div className="setting-row" data-setting-id="watch">
          <div>
            <strong>继续观看</strong>
            <p>记住普通网页里视频的播放进度，在「浏览足迹 → 继续观看」里接着看；当前 {watch.rows} 条。</p>
          </div>
          <button
            role="switch"
            aria-checked={watch.enabled}
            aria-label="继续观看"
            data-testid="watch-setting"
            className={`toggle ${watch.enabled ? "on" : ""}`}
            onClick={() => {
              if (watch.enabled && watch.rows && typeof window !== 'undefined' && typeof window.confirm === 'function'
                && !window.confirm("关闭并清空全部观看进度？")) return;
              watch.settings(!watch.enabled);
            }}
          ><i /></button>
        </div>
      </div>
    </section>
  );
}

function PrivacySection({ state, onOpenPanel, onOpenPrivate }: {
  state: Snapshot;
  onOpenPanel: (panel: SettingsOpenPanel) => void;
  onOpenPrivate: () => void;
}) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="privacy">
      <p className="settings-section-lead">站点拦截、无痕浏览与密码本；规则和站点开关在各自面板里管理。</p>
      <div className="settings-card">
        <h3><Shield size={18} />隐私与拦截</h3>
        <div className="setting-row" data-setting-id="privacy-adblock">
          <div>
            <strong>{state.adBlock?.enabled ? "已开启广告拦截" : "已关闭广告拦截"}</strong>
            <p>{state.adBlock?.builtIn ? `内置 ${state.adBlock.builtIn} 条规则；` : ""}管理自定义规则、网站白名单和无痕标签。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-privacy" onClick={() => onOpenPanel('privacy')}>管理隐私</button>
        </div>
        <div className="setting-row" data-setting-id="private-mode">
          <div>
            <strong>无痕浏览</strong>
            <p>不记入历史；关闭最后一个无痕页后清理这组网站数据。无痕页不运行用户脚本，也不能导入导出。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-private" disabled={!state.privateAvailable}
            title={state.privateAvailable ? undefined : "界面预览不支持无痕隔离"} onClick={onOpenPrivate}>
            <VenetianMask size={15} />新建无痕标签
          </button>
        </div>
      </div>
      <div className="settings-card">
        <h3><KeyRound size={18} />密码本</h3>
        <div className="setting-row" data-setting-id="credentials">
          <div>
            <strong>{state.credentialsLocked ? "密码本已锁定" : `${state.credentials?.length ?? 0} 条密码记录`}</strong>
            <p>本地加密保存并支持表单填充；密码只进入加密完整备份，不进入普通备份。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-credentials" onClick={() => onOpenPanel('credentials')}>
            管理密码本<ChevronRight size={14} />
          </button>
        </div>
      </div>
    </section>
  );
}

function NetworkSection({ state, invoke, invokeRaw, onOpenPanel }: {
  state: Snapshot;
  invoke: SettingsInvoke;
  invokeRaw: SettingsInvoke;
  onOpenPanel: (panel: SettingsOpenPanel) => void;
}) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="network">
      <p className="settings-section-lead">下载位置与速度、连接与订阅、DNS 解析。</p>
      <div className="settings-card">
        <h3><ArrowDownToLine size={18} />下载</h3>
        <div className="setting-row setting-row-wrap" data-setting-id="download-folder">
          <div>
            <strong>下载文件夹</strong>
            <p>已完成的文件保存在本机下载目录。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-download-folder" onClick={() => void invoke("openFolder")}>
            <FolderOpen size={15} />打开下载文件夹
          </button>
        </div>
        <div className="setting-row" data-setting-id="download-connections">
          <div>
            <strong>每个任务的下载连接数</strong>
            <p>服务器不支持分段时自动使用单连接。</p>
          </div>
          <select aria-label="下载连接数" value={state.settings.connections}
            onChange={event => void invoke("settings", { connections: Number(event.target.value) })}>
            {[2, 4, 8, 16].map(n => <option value={n} key={n}>{n} 个连接</option>)}
          </select>
        </div>
        <div className="setting-row" data-setting-id="download-limit">
          <div>
            <strong>整体下载限速</strong>
            <p>限制所有下载任务合计速度；下载中心也可随时调整。</p>
          </div>
          <select aria-label="整体下载限速" value={state.settings.downloadLimit ?? 0}
            onChange={event => void invoke("settings", { downloadLimit: Number(event.target.value) })}>
            {DOWNLOAD_LIMITS.map(value => <option value={value} key={value}>{limitLabel(value)}</option>)}
          </select>
        </div>
      </div>
      <div className="settings-card">
        <h3><Globe2 size={18} />连接与订阅</h3>
        <div className="setting-row" data-setting-id="proxy">
          <div>
            <strong>{state.proxy?.blocked ? '已阻止直连' : state.proxy?.enabled ? `已连接${state.proxy.node ? ` · ${state.proxy.node}` : ""}` : "未连接"}</strong>
            <p>{state.profiles?.length ? `${state.profiles.length} 个订阅；` : ""}管理 Clash 订阅、节点与连接状态。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-proxy" onClick={() => onOpenPanel('proxy')}>
            管理连接<ChevronRight size={14} />
          </button>
        </div>
      </div>
      <div className="settings-card">
        <h3><Globe2 size={18} />DNS</h3>
        <DnsSettings state={state} invoke={invokeRaw} />
      </div>
    </section>
  );
}

function MigrationSection({ state, invokeRaw, readOnly, backRef }: {
  state: Snapshot;
  invokeRaw: SettingsInvoke;
  readOnly: boolean;
  backRef?: MutableRefObject<(() => boolean) | null>;
}) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="migration">
      <BackupSettings state={state} invoke={invokeRaw} readOnly={readOnly} backRef={backRef} />
    </section>
  );
}

function AdvancedSection({ state, invoke, channel, update, onOpenPanel, onRoute, inspectable, debugBlocked, hasPrivateTabs }: {
  state: Snapshot;
  invoke: SettingsInvoke;
  channel: ReleaseChannel;
  update: UpdateInfo | null;
  onOpenPanel: (panel: SettingsOpenPanel) => void;
  onRoute: (route: SettingsRoute, focusId?: string) => void;
  inspectable: boolean;
  debugBlocked: boolean;
  hasPrivateTabs: boolean;
}) {
  return (
    <section className="settings-section" data-testid="settings-section" data-section="advanced">
      <p className="settings-section-lead">用户脚本、开发者工具，以及版本与许可。</p>
      <div className="settings-card">
        <h3><Puzzle size={18} />插件与用户脚本</h3>
        <div className="setting-row scripts-setting-row" data-setting-id="scripts">
          <div>
            <strong>{state.scripts?.length ?? 0} 个脚本 · {state.scripts?.filter(script => script.enabled).length ?? 0} 个已启用</strong>
            <p>轻量页面脚本，非 Chrome 扩展。安装前请审阅源码与匹配范围。</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-scripts" onClick={() => onOpenPanel("scripts")}>
            管理用户脚本<ChevronRight size={14} />
          </button>
        </div>
      </div>
      <DeveloperCard state={state} invoke={invoke} inspectable={inspectable} debugBlocked={debugBlocked} hasPrivateTabs={hasPrivateTabs} />
      <div className="settings-card">
        <h3><CircleHelp size={18} />关于与版本</h3>
        <div className="setting-row" data-setting-id="about">
          <div>
            <strong>Mica v{state.version} · {CHANNEL_LABELS[channel]}</strong>
            <p>{update ? update.message || (update.available ? `发现新版本 ${update.version}` : "当前已是最新正式版本") : "查看版本渠道、检查更新、开源仓库与许可。"}</p>
          </div>
          <button type="button" className="subtle" data-testid="settings-open-about" onClick={() => onRoute('about')}>
            关于与版本<ChevronRight size={14} />
          </button>
        </div>
      </div>
    </section>
  );
}

function DeveloperCard({ state, invoke, inspectable, debugBlocked, hasPrivateTabs }: {
  state: Snapshot;
  invoke: SettingsInvoke;
  inspectable: boolean;
  debugBlocked: boolean;
  hasPrivateTabs: boolean;
}) {
  const [confirmation, setConfirmation] = useState<'developer' | 'usb' | null>(null);
  const [busy, setBusy] = useState('');
  async function run(key: string, fn: () => Promise<void>) {
    if (busy) return;
    setBusy(key);
    try { await fn(); } finally { setBusy(''); }
  }
  return (
    <div className="settings-card developer-card" data-setting-id="developer-mode">
      <h3><Code2 size={18} />开发者工具</h3>
      <div className="setting-row">
        <div>
          <strong>开发者模式</strong>
          <p>默认关闭。允许本机诊断当前网页，不授予脚本原生权限。{hasPrivateTabs && state.platform === "android" ? " 有无痕页打开，关闭全部无痕页后才能开启 Android 调试。" : ""}</p>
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
              setConfirmation(null);
              void run("developer", async () => {
                await invoke("settings", { developerMode: false, webDebugging: false });
              });
            } else setConfirmation("developer");
          }}
        ><i /></button>
      </div>
      {confirmation === "developer" && (
        <div className="developer-confirmation" role="group" aria-labelledby="developer-warning-title" data-testid="developer-confirmation">
          <strong id="developer-warning-title">仅向你信任的本机诊断工具开放</strong>
          <p>开发者工具可以读取、修改网页内容、执行 JavaScript，并可能查看登录会话和敏感数据。不要按陌生人的指示粘贴或执行代码。Android 的 USB WebView 调试需要在下方单独授权。</p>
          <div>
            <button type="button" className="subtle" disabled={!!busy} onClick={() => setConfirmation(null)}>取消</button>
            <button type="button" className="primary" data-testid="developer-confirm-enable" disabled={!!busy} onClick={() => void run("developer", async () => {
              await invoke("settings", { developerMode: true });
              setConfirmation(null);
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
                  setConfirmation(null);
                  void run("usb", async () => { await invoke("settings", { webDebugging: false }); });
                } else setConfirmation("usb");
              }}
            ><i /></button>
          </div>
          {confirmation === "usb" && state.settings.developerMode && (
            <div className="developer-confirmation" role="group" aria-labelledby="usb-warning-title" data-testid="web-debugging-confirmation">
              <strong id="usb-warning-title">所有 WebView 都可能被检查</strong>
              <p>Android 调试开关作用于整个应用：包括浏览器界面、全部网页和登录会话，可能暴露页面内容、存储及敏感数据。请仅连接你信任并授权 USB 调试的电脑，使用后立即关闭。</p>
              <div>
                <button type="button" className="subtle" disabled={!!busy} onClick={() => setConfirmation(null)}>取消</button>
                <button type="button" className="primary" data-testid="web-debugging-confirm-enable" disabled={!!busy} onClick={() => void run("usb", async () => {
                  await invoke("settings", { webDebugging: true });
                  setConfirmation(null);
                })}>仅本次会话允许调试</button>
              </div>
            </div>
          )}
          <div className="setting-row developer-inspect-row">
            <div>
              <strong>通过可信电脑检查网页</strong>
              <p>连接 USB 后，在电脑 Chromium 浏览器中打开 chrome://inspect/#devices；需要手机的开发者选项与 USB 调试授权。</p>
            </div>
            <button type="button" className="subtle" data-testid="open-devtools" disabled={!!busy || !state.settings.developerMode}
              onClick={() => void run("inspect", async () => { await invoke("openDevTools"); })}>
              <Code2 size={15} />查看检查说明
            </button>
          </div>
        </>
      ) : (
        <div className="setting-row developer-inspect-row">
          <div>
            <strong>检查当前网页</strong>
            <p>只打开当前 HTTP(S) 网页的 DevTools，不检查浏览器界面。{!inspectable ? "请先打开一个普通网页。" : "仅限本机诊断使用。"}</p>
          </div>
          <button type="button" className="subtle" data-testid="open-devtools" disabled={!!busy || !state.settings.developerMode || !inspectable}
            onClick={() => void run("inspect", async () => { await invoke("openDevTools"); })}>
            <Code2 size={15} />检查当前网页
          </button>
        </div>
      )}
    </div>
  );
}

function AboutPage({ state, invoke, channel, isPreview, update, checking, onCheckUpdate }: {
  state: Snapshot;
  invoke: SettingsInvoke;
  channel: ReleaseChannel;
  isPreview: boolean;
  update: UpdateInfo | null;
  checking: boolean;
  onCheckUpdate: () => Promise<void>;
}) {
  const [copied, setCopied] = useState(false);
  const [copying, setCopying] = useState(false);
  async function copyDiagnostics() {
    if (copying) return;
    setCopying(true); setCopied(false);
    try {
      const result = await invoke('copyDiagnostics') as { copied?: boolean } | undefined;
      if (result?.copied) setCopied(true);
    } finally { setCopying(false); }
  }
  return (
    <section className="settings-section" data-testid="settings-section" data-section="about">
      <div className="settings-card about-card" data-testid="settings-about">
        <div className="about-brand">
          <MicaMark />
          <div>
            <h2>Mica<span>.</span></h2>
            <p>
              让浏览，轻一点。 <span>v{state.version}</span>
              <b className="about-channel" data-testid="about-channel" data-channel={channel}>{CHANNEL_LABELS[channel]}</b>
            </p>
          </div>
        </div>
        <div className="about-description">
          Windows 使用 Chromium，Android 使用系统 WebView。界面共享，体验一致。这个项目还在成长，尚不是经过安全审计的生产级浏览器。
        </div>
        <dl className="about-build" data-testid="about-build">
          <div><dt>构建</dt><dd data-testid="about-build-id">{state.build?.id ?? '未记录'}</dd></div>
          <div><dt>构建时间</dt><dd>{state.build?.builtAt ? new Date(state.build.builtAt).toLocaleString() : '未记录'}</dd></div>
          {state.runtime && <div><dt>{state.runtime.engine}</dt><dd>{state.runtime.engineVersion}
            {state.runtime.electron ? ` · Electron ${state.runtime.electron}` : ''}</dd></div>}
          {state.runtime?.applicationId && <div><dt>应用标识</dt><dd>{state.runtime.applicationId}</dd></div>}
          {state.build?.sourceSha256 && <div><dt>源码输入 SHA-256</dt><dd className="about-build-digest">{state.build.sourceSha256}</dd></div>}
        </dl>
        <div className="about-diagnostics">
          <button type="button" className="subtle" data-testid="copy-diagnostics" disabled={isPreview || copying}
            onClick={() => void copyDiagnostics()}><Copy size={15} />复制诊断信息</button>
          {copied && <span role="status" data-testid="diagnostics-copied">已复制</span>}
        </div>
        <div className="update-row">
          <div>
            <strong>检查新版本</strong>
            <p data-testid="update-message">
              {update
                ? update.message || (update.available ? `发现新版本 ${update.version}` : "当前已是最新正式版本")
                : isPreview ? "通过 GitHub Releases 稳定通道检查；预览草稿不参与更新" : "通过 GitHub Releases 稳定通道检查；预览草稿不参与更新"}
            </p>
          </div>
          <button className="subtle" data-testid="check-update" disabled={checking} onClick={() => void onCheckUpdate()}>
            {checking ? <LoaderCircle size={15} className="spin" /> : <RefreshCw size={15} />}
            检查更新
          </button>
        </div>
        {update?.available && (
          <div className="update-banner">
            <span>新版本准备好了，升级前会打开官方发布页，由你确认。</span>
            <button className="primary" onClick={() => void invoke("openRelease", { url: update.url })}>
              前往更新 <ExternalLink size={14} />
            </button>
          </div>
        )}
        <div className="about-links">
          <button onClick={() => void invoke("openExternal", { url: "https://github.com/smcloudcat/mica" })}>
            <BookOpen size={15} />开源仓库<ArrowUpRight size={13} />
          </button>
          <span>GPL-3.0 · 不含遥测与广告</span>
        </div>
        {state.platform === 'windows' && (
          <p className="about-unsigned" data-testid="about-unsigned">Windows 安装包未配置代码签名，首次运行可能触发 SmartScreen。</p>
        )}
        {state.platform === 'android' && (
          <p className="about-channel-note" data-testid="about-android-channel">开发包以 -dev 版本后缀和独立应用标识区分，不会覆盖正式版的数据。</p>
        )}
      </div>
      <div className="info-note">
        <CircleHelp size={16} />
        <span>支持本机密码本和用户脚本，不支持 Chrome 扩展或账号同步。</span>
      </div>
    </section>
  );
}

function SleepSettings({ state, invoke }: { state: Snapshot; invoke: SettingsInvoke }) {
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
    <div className="setting-row sleep-settings" data-setting-id="auto-sleep">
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

function DnsSettings({ state, invoke }: { state: Snapshot; invoke: SettingsInvoke }) {
  const saved = state.settings.dns ?? "";
  const strict = !!state.proxy?.secureDns;
  const locked = !!(state.proxy?.blocked || state.proxy?.connecting);
  const [draft, setDraft] = useState(saved);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState("");
  const [failed, setFailed] = useState(false);
  useEffect(() => { setDraft(saved); }, [saved]);
  const dirty = draft.trim() !== saved;
  const presets = [
    { label: strict ? "内置加密 DNS" : "系统默认", value: "" },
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
        : strict ? "已恢复内置加密 DNS。" : "已恢复系统 DNS。");
    } catch (error) {
      setFailed(true);
      setMessage(error instanceof Error ? error.message : "自定义 DNS 无法启用，原网络未改变");
    } finally { setBusy(false); }
  }
  return (
    <div className="setting-row dns-setting-row" data-setting-id="dns">
      <div>
        <strong>自定义 DNS</strong>
        <p>{locked ? '代理保护正在拦截请求，恢复网络后可更改 DNS。' : strict
          ? '代理仅使用 HTTPS 加密 DNS，忽略已保存的明文地址。留空时使用内置加密 DNS。'
          : '填写 1–3 个公网 IP 或加密 DNS 地址（https://...，逗号分隔），留空用系统 DNS。启用前会实测解析。'}</p>
        {message && <p role={failed ? "alert" : "status"} className={failed ? "dns-message-error" : "dns-message-ok"}>{message}</p>}
      </div>
      <div className="dns-controls">
        <input type="text" aria-label="自定义 DNS" data-testid="dns-input" maxLength={500} autoComplete="off"
          spellCheck={false} placeholder={strict ? 'https://dns.alidns.com/dns-query' : '如 https://dns.alidns.com/dns-query 或 223.5.5.5'} value={draft} disabled={busy || locked}
          onChange={(event) => { setDraft(event.target.value); setMessage(""); setFailed(false); }} />
        <button type="button" className="subtle" data-testid="dns-save" disabled={busy || locked || !dirty}
          onClick={() => void save(draft)}>{busy ? "测试中…" : "应用"}</button>
        <div className="dns-presets">
          {presets.map((preset) => (
            <button key={preset.label} type="button" className="subtle" disabled={busy || locked || preset.value === saved || (strict && !!preset.value && !preset.value.startsWith('https://'))}
              onClick={() => { setDraft(preset.value); void save(preset.value); }}>{preset.label}</button>
          ))}
        </div>
      </div>
    </div>
  );
}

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

function SearchSettings({ state, invoke }: { state: Snapshot; invoke: SettingsInvoke }) {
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
      <div className="setting-row" data-setting-id="search-engine">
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
