import type { ButtonHTMLAttributes, ReactNode } from 'react';
import './ui.css';

export type IconButtonProps = Omit<ButtonHTMLAttributes<HTMLButtonElement>, 'aria-label' | 'title'> & {
  /** 无障碍名称：读屏与悬停提示共用，必填，避免无名图标按钮 */
  label: string;
  /** 切换型按钮传 true / false（映射 aria-pressed）；一次性动作不传 */
  pressed?: boolean;
  /** 当前选中底板（不改变 aria-pressed 语义，用于非切换型的高亮） */
  active?: boolean;
  children: ReactNode;
  className?: string;
};

export function IconButton({
  label,
  pressed,
  active = false,
  children,
  className = '',
  type = 'button',
  ...rest
}: IconButtonProps) {
  return (
    <button
      {...rest}
      type={type}
      className={`ui-icon-btn${active ? ' is-active' : ''}${className ? ` ${className}` : ''}`}
      aria-label={label}
      aria-pressed={pressed}
      title={label}
    >
      {children}
    </button>
  );
}
