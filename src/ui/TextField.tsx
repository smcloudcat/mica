import { useId, type InputHTMLAttributes } from 'react';
import './ui.css';

export type TextFieldProps = Omit<InputHTMLAttributes<HTMLInputElement>, 'onChange' | 'value' | 'className' | 'id'> & {
  /** 常显标签，不拿占位符当标签 */
  label: string;
  value: string;
  onChange: (value: string) => void;
  /** 错误文案：字段下方持续显示，aria-invalid + aria-describedby 同步 */
  error?: string;
  hint?: string;
  id?: string;
  className?: string;
};

export function TextField({
  label,
  value,
  onChange,
  error,
  hint,
  id,
  className = '',
  ...rest
}: TextFieldProps) {
  const auto = useId();
  const inputId = id ?? `ui-field-${auto}`;
  const hintId = hint ? `${inputId}-hint` : undefined;
  const errorId = error ? `${inputId}-error` : undefined;
  const describedBy = [hintId, errorId].filter(Boolean).join(' ') || undefined;
  return (
    <div className={`ui-field${error ? ' has-error' : ''}${className ? ` ${className}` : ''}`}>
      <label className="ui-field-label" htmlFor={inputId}>{label}</label>
      <input
        {...rest}
        id={inputId}
        className="ui-field-input"
        value={value}
        onChange={event => onChange(event.target.value)}
        aria-invalid={error ? true : undefined}
        aria-describedby={describedBy}
      />
      {hint && <p className="ui-field-hint" id={hintId}>{hint}</p>}
      {error && <p className="ui-field-error" id={errorId} role="alert">{error}</p>}
    </div>
  );
}
