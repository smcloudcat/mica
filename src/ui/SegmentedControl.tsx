import { useRef, type KeyboardEvent, type ReactNode } from 'react';
import './ui.css';

export type SegmentOption<T extends string = string> = {
  value: T;
  label: ReactNode;
  testId?: string;
};

export type SegmentedControlProps<T extends string = string> = {
  /** 组名，读屏念作「界面主题 选项组」 */
  label: string;
  options: ReadonlyArray<SegmentOption<T>>;
  value: T;
  onChange: (value: T) => void;
  className?: string;
  testId?: string;
  disabled?: boolean;
};

/** 2–4 项分段控件：aria-pressed + 方向键 / Home / End 切换，焦点不丢 */
export function SegmentedControl<T extends string = string>({
  label,
  options,
  value,
  onChange,
  className = '',
  testId,
  disabled = false,
}: SegmentedControlProps<T>) {
  const refs = useRef<Array<HTMLButtonElement | null>>([]);
  const selectedIndex = options.findIndex(option => option.value === value);

  const move = (from: number) => {
    const target = ((from % options.length) + options.length) % options.length;
    const option = options[target];
    if (!option) return;
    if (option.value !== value) onChange(option.value);
    refs.current[target]?.focus();
  };

  const onKeyDown = (event: KeyboardEvent<HTMLButtonElement>, index: number) => {
    if (event.key === 'ArrowRight' || event.key === 'ArrowDown') { event.preventDefault(); move(index + 1); }
    else if (event.key === 'ArrowLeft' || event.key === 'ArrowUp') { event.preventDefault(); move(index - 1); }
    else if (event.key === 'Home') { event.preventDefault(); move(0); }
    else if (event.key === 'End') { event.preventDefault(); move(options.length - 1); }
  };

  return (
    <div
      className={`ui-segmented${className ? ` ${className}` : ''}`}
      role="group"
      aria-label={label}
      data-testid={testId}
    >
      {options.map((option, index) => {
        const selected = option.value === value;
        return (
          <button
            key={option.value}
            ref={element => { refs.current[index] = element; }}
            type="button"
            className={`ui-segment${selected ? ' is-selected' : ''}`}
            aria-pressed={selected}
            tabIndex={selected || (selectedIndex < 0 && index === 0) ? 0 : -1}
            disabled={disabled}
            data-testid={option.testId}
            onClick={() => onChange(option.value)}
            onKeyDown={event => onKeyDown(event, index)}
          >
            {option.label}
          </button>
        );
      })}
    </div>
  );
}
