import type { ReactNode } from 'react';
import './ui.css';

export type ListRowProps = {
  title: ReactNode;
  subtitle?: ReactNode;
  /** 尾注：时间、计数、状态等，等宽数字，不换行 */
  meta?: ReactNode;
  leading?: ReactNode;
  actions?: ReactNode;
  className?: string;
  testId?: string;
};

/** 列表行：主信息（标题最多两行 + 次行）/ 尾注 / 操作 三段，行本身不加圆角与阴影 */
export function ListRow({ title, subtitle, meta, leading, actions, className = '', testId }: ListRowProps) {
  return (
    <div className={`ui-row${className ? ` ${className}` : ''}`} data-testid={testId}>
      <div className="ui-row-main">
        {leading && <span className="ui-row-leading" aria-hidden="true">{leading}</span>}
        <div className="ui-row-text">
          <strong className="ui-row-title">{title}</strong>
          {subtitle && <span className="ui-row-sub">{subtitle}</span>}
        </div>
      </div>
      {meta ? <span className="ui-row-meta">{meta}</span> : <span aria-hidden="true" />}
      {actions ? <div className="ui-row-actions">{actions}</div> : <span aria-hidden="true" />}
    </div>
  );
}

export type CardProps = {
  title?: ReactNode;
  actions?: ReactNode;
  children: ReactNode;
  className?: string;
  testId?: string;
};

/** 卡片：圆角 12、内边距 16–20、无阴影（阴影只留给浮层） */
export function Card({ title, actions, children, className = '', testId }: CardProps) {
  return (
    <section className={`ui-card${className ? ` ${className}` : ''}`} data-testid={testId}>
      {(title || actions) && (
        <header className="ui-card-head">
          {title && <h3 className="ui-card-title">{title}</h3>}
          {actions && <div className="ui-card-actions">{actions}</div>}
        </header>
      )}
      <div className="ui-card-body">{children}</div>
    </section>
  );
}
