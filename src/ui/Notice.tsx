import type { ReactNode } from 'react';
import { CircleAlert, CircleCheck, Info } from 'lucide-react';
import './ui.css';

export type NoticeTone = 'info' | 'success' | 'error';

export type NoticeProps = {
  tone?: NoticeTone;
  title?: ReactNode;
  children?: ReactNode;
  actions?: ReactNode;
  className?: string;
  testId?: string;
};

const ICONS = { info: Info, success: CircleCheck, error: CircleAlert } as const;

/** 内联提示：图标 + 标题 + 文案 + 底色四重编码；持续到条件消失，错误不用 toast 承载 */
export function Notice({ tone = 'info', title, children, actions, className = '', testId }: NoticeProps) {
  const Icon = ICONS[tone];
  return (
    <div
      className={`ui-notice ui-notice-${tone}${className ? ` ${className}` : ''}`}
      role={tone === 'error' ? 'alert' : 'status'}
      data-tone={tone}
      data-testid={testId}
    >
      <Icon className="ui-notice-icon" size={18} aria-hidden="true" />
      <div className="ui-notice-body">
        {title && <strong className="ui-notice-title">{title}</strong>}
        {children && <div className="ui-notice-text">{children}</div>}
      </div>
      {actions && <div className="ui-notice-actions">{actions}</div>}
    </div>
  );
}
