import { useEffect, useState, type ReactNode } from 'react';
import { CircleAlert, CloudOff, Globe2, Inbox, RefreshCw, Waypoints, WifiOff, X } from 'lucide-react';
import { Button } from './Button';
import './ui.css';

/* 0.8.0 B6：四类页面级状态件（空 / 慢 / 错 / 断）。
   规则见评审报告 09 节：
   - 空：图标 + 一句原因 + 一个主按钮，讲下一步；
   - 慢：约 400ms 无反馈即出不阻塞的进度指示，超过约 1 秒给可见进度与停止；
   - 错：就地原因 + 重试，保留已填输入（由调用方保留）；
   - 断：顶部持久横幅区分网络／DNS／代理三因，网页区给重试，不自动重复提交。 */

export type ConnectionCause = 'network' | 'dns' | 'proxy';

/** 把网页失败文案与当前连接状态归成三类原因之一；归不进去返回 null（按普通错误呈现） */
export function classifyConnectionCause(
  error: string,
  context: { proxyEnabled?: boolean; online?: boolean } = {},
): ConnectionCause | null {
  const text = String(error || '');
  if (text.includes('WebRTC 直连保护')) return null;
  if (context.online === false) return 'network';
  if (context.proxyEnabled) return 'proxy';
  if (/解析|DNS/i.test(text)) return 'dns';
  if (/网络连接已断开|无法连接网站|连接中断|ERR_INTERNET|ERR_CONNECTION|ERR_NETWORK/i.test(text)) return 'network';
  return null;
}

export const CONNECTION_COPY: Record<ConnectionCause, { title: string; hint: string }> = {
  network: {
    title: '网络已断开',
    hint: '设备当前没有可用网络。恢复网络后点击重试；历史与收藏仍可在离线时查看。',
  },
  dns: {
    title: '域名解析失败',
    hint: '无法把网址解析为地址。检查网络、DNS 或连接设置后重试；历史与收藏无需联网。',
  },
  proxy: {
    title: '连接与订阅不可用',
    hint: '当前代理或 DNS 订阅无法转发请求。可在连接与订阅里切换节点或暂时断开后重试。',
  },
};

const CAUSE_ICON = { network: WifiOff, dns: Globe2, proxy: Waypoints } as const;

export type EmptyStateProps = {
  icon?: ReactNode;
  title: string;
  description?: ReactNode;
  /** 唯一主按钮（或主操作组） */
  action?: ReactNode;
  /** 次级动作，例如「重置筛选」 */
  secondaryAction?: ReactNode;
  actionsClassName?: string;
  compact?: boolean;
  className?: string;
  testId?: string;
};

/** 空状态：图标 + 原因 + 下一步动作 */
export function EmptyState({
  icon,
  title,
  description,
  action,
  secondaryAction,
  actionsClassName = '',
  compact = false,
  className = '',
  testId,
}: EmptyStateProps) {
  return (
    <div
      className={`ui-state ui-empty-state${compact ? ' is-compact' : ''}${className ? ` ${className}` : ''}`}
      data-testid={testId}
    >
      <span className="ui-state-icon" aria-hidden="true">{icon ?? <Inbox size={28} />}</span>
      <h3 className="ui-state-title">{title}</h3>
      {description && <p className="ui-state-text">{description}</p>}
      {(action || secondaryAction) && (
        <div className={`ui-state-actions${actionsClassName ? ` ${actionsClassName}` : ''}`}>
          {action}
          {secondaryAction}
        </div>
      )}
    </div>
  );
}

export type ErrorStateProps = {
  icon?: ReactNode;
  title?: string;
  /** 就地原因：调用方的真实错误文案，持续显示直到条件消失 */
  reason: ReactNode;
  cause?: ConnectionCause | null;
  retryLabel?: string;
  onRetry?: () => void;
  secondaryAction?: ReactNode;
  className?: string;
  testId?: string;
};

/** 错误状态：就地原因 + 重试 + 可选次级动作 */
export function ErrorState({
  icon,
  title = '这次没能抵达',
  reason,
  cause = null,
  retryLabel = '重新加载',
  onRetry,
  secondaryAction,
  className = '',
  testId = 'error-state',
}: ErrorStateProps) {
  const fallback = cause === 'dns' ? <Globe2 size={30} /> : cause ? <CloudOff size={30} /> : <CircleAlert size={30} />;
  return (
    <div
      className={`ui-state ui-error-state${className ? ` ${className}` : ''}`}
      data-testid={testId}
      data-cause={cause ?? 'generic'}
      role="alert"
    >
      <span className="ui-state-icon" aria-hidden="true">{icon ?? fallback}</span>
      <h3 className="ui-state-title">{title}</h3>
      <p className="ui-state-text">{reason}</p>
      {(onRetry || secondaryAction) && (
        <div className="ui-state-actions">
          {onRetry && (
            <Button variant="primary" onClick={onRetry} icon={<RefreshCw size={16} />}>{retryLabel}</Button>
          )}
          {secondaryAction}
        </div>
      )}
    </div>
  );
}

/** 慢加载阈值：400ms 出非阻塞指示，1s 给可见进度与停止 */
export const SLOW_HINT_MS = 400;
export const SLOW_STOP_MS = 1000;

export type SlowLoadProgressProps = {
  loading: boolean;
  onStop?: () => void;
  label?: string;
  testId?: string;
};

/** 慢加载：覆盖在页面区顶部，不改变网页视口尺寸（避免加载完成时跳位） */
export function SlowLoadProgress({
  loading,
  onStop,
  label = '正在加载',
  testId = 'slow-load',
}: SlowLoadProgressProps) {
  const [phase, setPhase] = useState<'idle' | 'hint' | 'slow'>('idle');
  useEffect(() => {
    if (!loading) {
      setPhase('idle');
      return;
    }
    const hint = setTimeout(() => setPhase('hint'), SLOW_HINT_MS);
    const slow = setTimeout(() => setPhase('slow'), SLOW_STOP_MS);
    return () => {
      clearTimeout(hint);
      clearTimeout(slow);
    };
  }, [loading]);
  if (!loading || phase === 'idle') return null;
  return (
    <div
      className={`ui-slow-load is-${phase}`}
      data-testid={testId}
      data-phase={phase}
      data-loading-tick={phase === 'slow' ? 'stop' : 'hint'}
    >
      <div className="ui-slow-track" aria-hidden="true"><i /></div>
      {phase === 'slow' && (
        <div className="ui-slow-body">
          <span className="ui-slow-text">{label}较慢，可以继续等待或停止加载。</span>
          {onStop && <Button variant="secondary" onClick={onStop} icon={<X size={15} />}>停止加载</Button>}
        </div>
      )}
      <span className="sr-only" role="status" aria-live="polite">
        {phase === 'slow' ? `${label}较慢，可停止加载` : label}
      </span>
    </div>
  );
}

export type OfflineBannerProps = {
  cause: ConnectionCause;
  onRetry?: () => void;
  retrying?: boolean;
  testId?: string;
};

/** 断网／解析／代理横幅：顶部持久显示，直到重试成功或条件消失；不自动重复提交 */
export function OfflineBanner({
  cause,
  onRetry,
  retrying = false,
  testId = 'offline-banner',
}: OfflineBannerProps) {
  const copy = CONNECTION_COPY[cause];
  const Icon = CAUSE_ICON[cause];
  return (
    <div
      className={`ui-offline-banner cause-${cause}`}
      data-testid={testId}
      data-cause={cause}
      role="status"
      aria-live="polite"
    >
      <Icon className="ui-offline-icon" size={18} aria-hidden="true" />
      <div className="ui-offline-text">
        <strong>{copy.title}</strong>
        <span>{copy.hint}</span>
      </div>
      {onRetry && (
        <Button variant="secondary" loading={retrying} onClick={onRetry} icon={<RefreshCw size={15} />}>
          重试
        </Button>
      )}
    </div>
  );
}
