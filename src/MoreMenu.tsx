import { useEffect, useLayoutEffect, useRef, useState, type ReactNode } from 'react';
import { Ellipsis } from 'lucide-react';
import { Button, IconButton } from './ui';

export type MoreMenuItem = {
  id: string;
  label: string;
  icon: ReactNode;
  onSelect: () => void;
  testId?: string;
  /** 数量角标（如进行中的下载数） */
  badge?: number | string;
  /** 当前处于开启/激活状态（只做视觉提示，语义由 aria-label 说明） */
  active?: boolean;
};

/**
 * 顶栏「更多」菜单：连接、下载、页面工具、设置统一收进这里，逐项与独立入口同名同行为。
 * 键盘：Enter/Space/↓ 打开并聚焦首项，↑/↓/Home/End 移动，Esc 关闭并把焦点还给触发按钮。
 */
export function MoreMenu({ open, onOpenChange, items, label = '更多', nativePopup, onError }: {
  open: boolean;
  onOpenChange: (open: boolean) => void;
  items: MoreMenuItem[];
  label?: string;
  nativePopup?: (items: Array<{id: string; label: string}>, x: number, y: number) => Promise<unknown>;
  onError?: () => void;
}) {
  const root = useRef<HTMLDivElement>(null);
  const menu = useRef<HTMLDivElement>(null);
  const [active, setActive] = useState(0);
  const [nativeOpen, setNativeOpen] = useState(false);
  const nativeBusy = useRef(false);
  const restoreFocus = useRef(false);
  const menuId = 'mica-more-menu';
  const trigger = () => root.current?.querySelector<HTMLButtonElement>('.more-trigger') ?? null;

  const focusItem = (index: number) => {
    const nodes = menu.current?.querySelectorAll<HTMLElement>('[role="menuitem"]');
    if (!nodes?.length) return;
    const next = ((index % nodes.length) + nodes.length) % nodes.length;
    setActive(next);
    nodes[next].focus({ preventScroll: true });
  };

  // 打开时把焦点移进菜单；通过 Esc 关闭时把焦点还给触发按钮。
  useLayoutEffect(() => {
    if (!open) {
      if (restoreFocus.current) {
        restoreFocus.current = false;
        trigger()?.focus({ preventScroll: true });
      }
      return;
    }
    setActive(0);
    focusItem(0);
  }, [open]);

  useEffect(() => {
    if (!open) return;
    const onPointerDown = (event: PointerEvent) => {
      if (!root.current?.contains(event.target as Node)) {
        restoreFocus.current = false;
        onOpenChange(false);
      }
    };
    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key !== 'Escape') return;
      event.preventDefault();
      event.stopPropagation();
      restoreFocus.current = true;
      onOpenChange(false);
    };
    window.addEventListener('pointerdown', onPointerDown, true);
    document.addEventListener('keydown', onKeyDown, true);
    return () => {
      window.removeEventListener('pointerdown', onPointerDown, true);
      document.removeEventListener('keydown', onKeyDown, true);
    };
  }, [open, onOpenChange]);

  const choose = (item: MoreMenuItem) => {
    restoreFocus.current = false;
    onOpenChange(false);
    item.onSelect();
  };
  const show = async () => {
    if (!nativePopup) { onOpenChange(!open); return; }
    if (nativeBusy.current) return;
    const rect = trigger()?.getBoundingClientRect();
    if (!rect) return;
    nativeBusy.current = true; setNativeOpen(true);
    try {
      const selected = await nativePopup(items.map(item => ({id: item.id, label: `${item.label}${item.badge ? ` (${item.badge})` : ''}`})), rect.left, rect.bottom);
      const item = items.find(row => row.id === selected);
      if (item) item.onSelect();
      else trigger()?.focus({preventScroll: true});
    } catch { onError?.(); }
    finally { nativeBusy.current = false; setNativeOpen(false); }
  };

  return <div className="toolbar-more" ref={root}>
    <IconButton
      label={label}
      className="more-trigger"
      data-testid="more-menu-button"
      aria-haspopup="menu"
      aria-expanded={open || nativeOpen}
      aria-controls={open ? menuId : undefined}
      onClick={() => void show()}
      onKeyDown={event => {
        if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
          event.preventDefault();
          if (nativePopup) { void show(); return; }
          if (!open) { onOpenChange(true); return; }
          focusItem(event.key === 'ArrowDown' ? active + 1 : active - 1);
        }
      }}
    >
      <Ellipsis size={20} />
    </IconButton>
    {open && <div
      className="more-menu"
      id={menuId}
      role="menu"
      aria-label={label}
      data-testid="more-menu"
      ref={menu}
      onKeyDown={event => {
        if (event.key === 'ArrowDown') { event.preventDefault(); focusItem(active + 1); }
        else if (event.key === 'ArrowUp') { event.preventDefault(); focusItem(active - 1); }
        else if (event.key === 'Home') { event.preventDefault(); focusItem(0); }
        else if (event.key === 'End') { event.preventDefault(); focusItem(items.length - 1); }
        else if (event.key === 'Tab') { restoreFocus.current = false; onOpenChange(false); }
      }}
    >
      {items.map((item, index) => <Button
        key={item.id}
        variant="ghost"
        role="menuitem"
        tabIndex={-1}
        icon={item.icon}
        className={`more-item${item.active ? ' is-active' : ''}`}
        data-testid={item.testId}
        onClick={() => choose(item)}
        onMouseEnter={() => setActive(index)}
      >
        <span className="more-label">{item.label}</span>
        {item.badge !== undefined && item.badge !== 0 && item.badge !== '' && <b className="more-badge">{item.badge}</b>}
      </Button>)}
    </div>}
  </div>;
}
