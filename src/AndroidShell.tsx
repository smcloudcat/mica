import { useEffect, useState, type ReactNode, type RefObject } from 'react';
import {
  ArrowDownToLine,
  ArrowLeft,
  ChevronRight,
  Globe2,
  History,
  Home,
  KeyRound,
  LayoutGrid,
  Moon,
  Puzzle,
  Settings2,
  Shield,
  ShieldCheck,
  ShieldOff,
  Star,
  Sun,
  VenetianMask,
  Wrench,
  X,
} from 'lucide-react';
import { IconButton } from './ui';
import type { Snapshot, Tab } from './types';

/** 平板/折叠屏常驻侧栏的宽度门槛；低于它（含分屏、竖屏）改用抽屉。 */
export const ANDROID_WIDE_QUERY = '(min-width: 900px)';

export function useMediaQuery(query: string) {
  const read = () =>
    typeof window !== 'undefined' && typeof window.matchMedia === 'function'
      ? window.matchMedia(query).matches
      : false;
  const [matches, setMatches] = useState(read);
  useEffect(() => {
    if (typeof window === 'undefined' || typeof window.matchMedia !== 'function') return;
    const mq = window.matchMedia(query);
    const apply = () => setMatches(mq.matches);
    apply();
    mq.addEventListener('change', apply);
    return () => mq.removeEventListener('change', apply);
  }, [query]);
  return matches;
}

export type AndroidPanel =
  | 'tabs'
  | 'tools'
  | 'downloads'
  | 'proxy'
  | 'bookmarks'
  | 'history'
  | 'credentials'
  | 'scripts'
  | 'privacy'
  | 'settings';

export type AndroidDrawerProps = {
  state: Snapshot;
  active?: Tab;
  privateMode: boolean;
  home: boolean;
  filterPaused: boolean;
  blockedCount: number;
  bookmarked: boolean;
  documentOpen: boolean;
  mark?: ReactNode;
  closeRef: RefObject<HTMLButtonElement | null>;
  onClose: () => void;
  onHome: () => void;
  onOpen: (panel: AndroidPanel) => void;
  onBookmark: () => void;
  onToggleTheme: () => void;
  resolvedTheme: 'light' | 'dark';
};

type RowProps = {
  icon: ReactNode;
  label: string;
  meta?: ReactNode;
  badge?: number;
  testId: string;
  onClick: () => void;
  className?: string;
};

/** 普通函数返回按钮节点（不是组件），测试宿主无需展开即可看到 data-testid 与行高样式。 */
function drawerRow({ icon, label, meta, badge, testId, onClick, className = '' }: RowProps) {
  return (
    <button
      type="button"
      className={`drawer-row${className ? ` ${className}` : ''}`}
      data-testid={testId}
      onClick={onClick}
    >
      <span className="drawer-row-icon" aria-hidden="true">{icon}</span>
      <span className="drawer-row-text">
        <span className="drawer-row-label">{label}</span>
        {meta !== undefined && meta !== '' && <span className="drawer-row-meta">{meta}</span>}
      </span>
      {badge !== undefined && badge > 0 && <b className="drawer-badge">{badge}</b>}
      <ChevronRight className="drawer-row-arrow" size={16} aria-hidden="true" />
    </button>
  );
}

/**
 * Android 抽屉（宽度 < 900px 或分屏/竖屏）：只做导航，不再把标签列表与资料卡塞进抽屉。
 * 分组顺序固定：无痕安全入口（仅无痕）→ 当前页面 → 导航 → 设置；每行 ≥48dp。
 */
export function AndroidDrawer(props: AndroidDrawerProps) {
  const {
    state, active, privateMode, home, filterPaused, blockedCount, bookmarked, documentOpen,
    mark, closeRef, onClose, onHome, onOpen, onBookmark, onToggleTheme, resolvedTheme,
  } = props;
  const activeDownloads = state.downloads.filter(item => item.status === 'downloading').length;
  const proxyText = state.proxy.blocked ? '已阻止直连' : state.proxy.connecting ? '正在切换网络'
    : state.proxy.enabled ? `已连接 · ${state.proxy.node || '浏览器专属代理'}` : '未连接 · Clash 订阅';
  return (
    <div className="android-drawer-panel" data-testid="android-drawer">
      <div className="brand">
        {mark}
        <span>mica<span className="brand-dot">.</span></span>
        <span className={`sidebar-mode${privateMode ? '' : ' is-normal'}`}>
          {privateMode ? <><VenetianMask size={12} />无痕</> : <><Globe2 size={12} />普通</>}
        </span>
        <button ref={closeRef} type="button" className="icon-btn drawer-close" aria-label="关闭菜单" data-testid="drawer-close" onClick={onClose}>
          <X size={20} />
        </button>
      </div>
      <nav className="drawer-groups" aria-label="浏览器菜单">
        {privateMode && drawerRow({
          icon: <VenetianMask size={18} />,
          label: '无痕浏览中',
          meta: '不记入历史 · 管理无痕页与拦截规则',
          testId: 'drawer-safety',
          className: 'drawer-safety',
          onClick: () => onOpen('privacy'),
        })}
        {!home && active && (
          <section className="drawer-group" aria-labelledby="drawer-group-page">
            <div className="section-label" id="drawer-group-page">当前页面</div>
            {documentOpen && drawerRow({
              icon: <Wrench size={18} />,
              label: '页面工具',
              meta: '查找 · 分享 · 保存 · 视频',
              testId: 'drawer-tools',
              onClick: () => onOpen('tools'),
            })}
            {drawerRow({
              icon: filterPaused ? <ShieldOff size={18} /> : <ShieldCheck size={18} />,
              label: '本页隐私与拦截',
              meta: filterPaused ? '本页已暂停拦截' : `已拦截 ${blockedCount} 次`,
              testId: 'drawer-privacy',
              onClick: () => onOpen('privacy'),
            })}
            {!privateMode && drawerRow({
              icon: <Star size={18} fill={bookmarked ? 'currentColor' : 'none'} />,
              label: bookmarked ? '已收藏此页' : '收藏此页',
              meta: active.title || active.url,
              testId: 'drawer-bookmark',
              onClick: onBookmark,
            })}
          </section>
        )}
        <section className="drawer-group" aria-labelledby="drawer-group-nav">
          <div className="section-label" id="drawer-group-nav">导航</div>
          {drawerRow({
            icon: <Home size={18} />,
            label: '主页',
            meta: home ? '当前页面' : '起始页',
            testId: 'drawer-home',
            onClick: onHome,
          })}
          {drawerRow({
            icon: <LayoutGrid size={18} />,
            label: '标签页',
            meta: `${state.tabs.length} 个`,
            testId: 'drawer-tabs',
            onClick: () => onOpen('tabs'),
          })}
          {drawerRow({
            icon: <Star size={18} />,
            label: '我的收藏',
            meta: state.bookmarks.length ? `${state.bookmarks.length} 条` : '还没有收藏',
            testId: 'drawer-bookmarks',
            onClick: () => onOpen('bookmarks'),
          })}
          {drawerRow({
            icon: <History size={18} />,
            label: '浏览足迹',
            meta: state.history.length ? `${state.history.length} 条` : '暂无记录',
            testId: 'drawer-history',
            onClick: () => onOpen('history'),
          })}
          {drawerRow({
            icon: <ArrowDownToLine size={18} />,
            label: '下载中心',
            meta: activeDownloads ? `${activeDownloads} 个进行中` : '暂无进行中任务',
            badge: activeDownloads,
            testId: 'drawer-downloads',
            onClick: () => onOpen('downloads'),
          })}
          {drawerRow({
            icon: <Globe2 size={18} />,
            label: '连接与订阅',
            meta: proxyText,
            testId: 'drawer-proxy',
            onClick: () => onOpen('proxy'),
          })}
          {drawerRow({
            icon: <KeyRound size={18} />,
            label: '密码本',
            meta: state.credentialsLocked ? '已锁定' : state.credentials.length ? `${state.credentials.length} 条` : '暂无记录',
            testId: 'drawer-credentials',
            onClick: () => onOpen('credentials'),
          })}
          {drawerRow({
            icon: <Puzzle size={18} />,
            label: '插件与用户脚本',
            meta: state.scripts.length ? `${state.scripts.length} 个` : '未安装',
            testId: 'drawer-scripts',
            onClick: () => onOpen('scripts'),
          })}
          {drawerRow({
            icon: <Shield size={18} />,
            label: '隐私与拦截',
            meta: state.adBlock.enabled ? '规则已开启' : '规则已关闭',
            testId: 'drawer-adblock',
            onClick: () => onOpen('privacy'),
          })}
        </section>
        <section className="drawer-group" aria-labelledby="drawer-group-settings">
          <div className="section-label" id="drawer-group-settings">设置</div>
          {drawerRow({
            icon: <Settings2 size={18} />,
            label: '偏好设置',
            meta: '外观 · 搜索 · 下载 · 备份',
            testId: 'drawer-settings',
            onClick: () => onOpen('settings'),
          })}
          {drawerRow({
            icon: resolvedTheme === 'dark' ? <Sun size={18} /> : <Moon size={18} />,
            label: resolvedTheme === 'dark' ? '切换到日间主题' : '切换到夜间主题',
            meta: resolvedTheme === 'dark' ? '当前深色' : '当前浅色',
            testId: 'drawer-theme',
            onClick: onToggleTheme,
          })}
        </section>
      </nav>
      <div className="sidebar-footnote">
        为好奇心，留一扇窗。<span>v{state.version}</span>
      </div>
    </div>
  );
}

/** 面板页头：Android 用「返回 + 标题」粘性页头；桌面/预览保留 eyebrow + 标题 + 关闭。设置二级页传入 onBack 逐级返回。 */
export function PanelHeader({ title, android, onClose, onBack, backLabel = '返回设置', children }: {
  title: string;
  android: boolean;
  onClose: () => void;
  onBack?: () => void;
  backLabel?: string;
  children?: ReactNode;
}) {
  if (android) {
    return (
      <div className="panel-header panel-header-android" data-testid="panel-header">
        <IconButton label={onBack ? backLabel : '返回'} className="panel-back" data-testid="panel-back" onClick={onBack ?? onClose}>
          <ArrowLeft size={20} />
        </IconButton>
        <h1>{title}<span>.</span></h1>
        {children && <div className="panel-header-actions">{children}</div>}
      </div>
    );
  }
  return (
    <div className="panel-header" data-testid="panel-header">
      <div>
        {onBack && (
          <button type="button" className="panel-back-link" data-testid="panel-back-link" onClick={onBack}>
            <ArrowLeft size={15} aria-hidden="true" />{backLabel}
          </button>
        )}
        <span className="eyebrow">YOUR MICA, YOUR WAY</span>
        <h1>{title}<span>.</span></h1>
      </div>
      <IconButton label="返回浏览" className="close-panel" onClick={onClose}>
        <X size={20} />
      </IconButton>
      {children}
    </div>
  );
}
