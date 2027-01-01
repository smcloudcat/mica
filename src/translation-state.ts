import { ActionError, actionError, nativeActionError } from './action-errors';

export type TranslationStatus = {
  status: 'idle' | 'collecting' | 'translating' | 'done' | 'cancelled' | 'error';
  total?: number; completed?: number; applied?: number; truncated?: boolean;
  scope?: 'page' | 'selection'; target?: string; mode?: 'bilingual' | 'translated'; error?: ActionError; text?: string;
};
export const translationIdle: TranslationStatus = { status: 'idle' };
const count = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= 160;
export function translationStatus(value: unknown): TranslationStatus | null {
  if (!value || typeof value !== 'object' || Array.isArray(value)) return null;
  const row = value as Record<string, unknown>;
  if (row.status === 'idle') return translationIdle;
  if (typeof row.status !== 'string' || !['collecting', 'translating', 'done', 'cancelled', 'error'].includes(row.status) ||
      !count(row.total) || !count(row.completed) || !count(row.applied) || row.completed > row.total || row.applied > row.completed ||
      row.status === 'done' && (row.total === 0 || row.completed !== row.total) || row.scope === 'selection' && row.applied !== 0 ||
      typeof row.truncated !== 'boolean' || typeof row.scope !== 'string' || !['page', 'selection'].includes(row.scope) ||
      typeof row.mode !== 'string' || !['bilingual', 'translated'].includes(row.mode) || typeof row.target !== 'string' ||
      !['zh-CN', 'zh-TW', 'en', 'ja', 'ko', 'fr', 'de', 'es', 'ru', 'pt', 'ar'].includes(row.target) ||
      row.text != null && (typeof row.text !== 'string' || row.text.length > 6000)) return null;
  return { status: row.status as TranslationStatus['status'], total: row.total, completed: row.completed,
    applied: row.applied, truncated: row.truncated, scope: row.scope as 'page' | 'selection', target: row.target as string,
    mode: row.mode as 'bilingual' | 'translated',
    ...(row.status === 'error' ? { error: typeof row.error === 'string' ? actionError(row.error, 'translatePage') : nativeActionError(row.error, 'translatePage') } : {}),
    ...(row.scope === 'selection' && typeof row.text === 'string' ? { text: row.text } : {}) };
}
export function translationErrorMessage(error: ActionError): string {
  return ({
    INVALID_INPUT: '没有可翻译的有效文本，或内容格式无效。选区翻译请先选中正文。',
    PERMISSION_DENIED: '翻译服务拒绝访问，请检查接口密钥、模型权限或服务配置。',
    CAPACITY_EXCEEDED: '内容、响应或服务额度已达限制，请缩小翻译范围或检查额度后重试。',
    NETWORK_FAILED: '翻译请求未完成，请检查网络或代理后重试。已显示的译文仍可恢复原文。',
    TIMEOUT: '翻译操作超时，请检查网络后重试。已显示的译文仍可恢复原文。',
  } as Partial<Record<ActionError['code'], string>>)[error.code] ?? error.message;
}
