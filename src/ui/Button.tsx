import type { ButtonHTMLAttributes, ReactNode } from 'react';
import './ui.css';

export type ButtonVariant = 'primary' | 'secondary' | 'ghost' | 'danger';

export type ButtonProps = Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'className'> & {
  variant?: ButtonVariant;
  /** 提交中：禁止重复点击，标签仍在布局中占位，按钮宽度不塌缩 */
  loading?: boolean;
  icon?: ReactNode;
  className?: string;
};

export function Button({
  variant = 'secondary',
  loading = false,
  icon,
  children,
  className = '',
  disabled,
  type = 'button',
  ...rest
}: ButtonProps) {
  return (
    <button
      {...rest}
      type={type}
      className={`ui-btn ui-btn-${variant}${loading ? ' is-loading' : ''}${className ? ` ${className}` : ''}`}
      disabled={disabled || loading || undefined}
      aria-busy={loading || undefined}
    >
      {loading && <span className="ui-btn-spinner" aria-hidden="true" />}
      <span className="ui-btn-label">
        {icon && <span className="ui-btn-icon" aria-hidden="true">{icon}</span>}
        {children}
      </span>
    </button>
  );
}
