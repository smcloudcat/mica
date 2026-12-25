import { useEffect, useRef, type ReactNode } from 'react';
import { X } from 'lucide-react';
import { IconButton } from './IconButton';
import './ui.css';

export type OverlayVariant = 'dialog' | 'drawer' | 'sheet';

export type OverlayProps = {
  open: boolean;
  title: string;
  onClose: () => void;
  variant?: OverlayVariant;
  children: ReactNode;
  footer?: ReactNode;
  className?: string;
  testId?: string;
};

const FOCUSABLE = [
  'a[href]',
  'button:not([disabled])',
  'input:not([disabled])',
  'select:not([disabled])',
  'textarea:not([disabled])',
  '[tabindex]:not([tabindex="-1"])',
].join(',');

/** 浮层（对话框 / 抽屉 / 底部工作表）：打开时焦点进入并受限，Esc 只关最上层，关闭后焦点回触发按钮 */
export function Overlay({ open, title, onClose, variant = 'dialog', children, footer, className = '', testId }: OverlayProps) {
  const panelRef = useRef<HTMLDivElement | null>(null);
  const restoreRef = useRef<HTMLElement | null>(null);
  const closeRef = useRef(onClose);
  closeRef.current = onClose;

  useEffect(() => {
    if (!open) return;
    restoreRef.current = document.activeElement instanceof HTMLElement ? document.activeElement : null;
    const panel = panelRef.current;
    const first = panel?.querySelector<HTMLElement>(FOCUSABLE);
    (first ?? panel)?.focus();
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.stopPropagation();
        closeRef.current();
        return;
      }
      if (event.key !== 'Tab' || !panel) return;
      const items = Array.from(panel.querySelectorAll<HTMLElement>(FOCUSABLE)).filter(item => item.offsetParent !== null);
      if (!items.length) { event.preventDefault(); panel.focus(); return; }
      const firstItem = items[0];
      const lastItem = items[items.length - 1];
      if (event.shiftKey && document.activeElement === firstItem) { event.preventDefault(); lastItem.focus(); }
      else if (!event.shiftKey && document.activeElement === lastItem) { event.preventDefault(); firstItem.focus(); }
    };
    document.addEventListener('keydown', onKeyDown, true);
    return () => {
      document.removeEventListener('keydown', onKeyDown, true);
      restoreRef.current?.focus?.();
    };
  }, [open]);

  if (!open) return null;
  return (
    <div
      className={`ui-overlay-backdrop ui-overlay-${variant}`}
      data-testid={testId}
      onMouseDown={event => { if (event.target === event.currentTarget) closeRef.current(); }}
    >
      <div
        ref={panelRef}
        className={`ui-overlay-panel ui-overlay-${variant}-panel${className ? ` ${className}` : ''}`}
        role="dialog"
        aria-modal="true"
        aria-label={title}
        tabIndex={-1}
      >
        <header className="ui-overlay-head">
          <h2 className="ui-overlay-title">{title}</h2>
          <IconButton label="关闭" onClick={() => closeRef.current()}><X size={18} /></IconButton>
        </header>
        <div className="ui-overlay-body">{children}</div>
        {footer && <footer className="ui-overlay-foot">{footer}</footer>}
      </div>
    </div>
  );
}
