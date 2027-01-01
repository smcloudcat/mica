import { actionError, nativeActionError, type ActionError, type ActionErrorCode } from './action-errors';

export const BACKUP_LABELS: Record<string, string> = {
  bookmarks: '我的收藏', history: '浏览足迹', searchQueries: '搜索记录',
  credentials: '密码本（含密码）', scripts: '用户脚本', settings: '界面设置', startSettings: '首页快捷网站与壁纸',
};

type Row = { key: string; label: string; text: string; ok: boolean; code?: ActionErrorCode };
export type BackupReceipt = {
  rows: Row[]; outcome: 'complete' | 'partial' | 'failed' | 'unconfirmed'; title: string;
  message: string; error?: string; retryAllowed: boolean;
};
const record = (value: unknown): Record<string, unknown> | null =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : null;
const count = (value: unknown): value is number => typeof value === 'number' && Number.isSafeInteger(value) && value >= 0 && value <= 10000;
const failure = (value: unknown): ActionError | null => value == null || value === '' ? null
  : typeof value === 'string' ? actionError(value, 'applyBackup') : nativeActionError(value, 'applyBackup');

export function backupReceipt(value: unknown, categories: string[], expected: Record<string, number>,
  saveStart: (value: unknown) => boolean): BackupReceipt {
  const wire = record(value), errors = record(wire?.errors);
  const chosen = [...new Set(categories)].filter(key => Object.hasOwn(BACKUP_LABELS, key));
  const counts = ['added', 'skipped', 'duplicates', 'capacity'].map(key => record(wire?.[key]));
  const headerValid = !!wire && !!counts.every(Boolean) && (wire.errors == null || !!errors);
  const numbers = (key: string) => {
    const [added, skipped, duplicates, capacity] = counts.map(items => items?.[key]);
    return count(added) && count(skipped) && count(duplicates) && count(capacity) && count(expected[key])
      && added + skipped === expected[key] && duplicates + capacity <= skipped
      ? { added, skipped, duplicates, capacity } : null;
  };
  const settingError = failure(wire?.settingsError);
  const rollback = chosen.some(key => failure(errors?.[key])?.code === 'ROLLBACK_FAILED')
    || (chosen.includes('settings') && settingError?.code === 'ROLLBACK_FAILED');
  let unconfirmed = !headerValid || !chosen.length || rollback;
  const incompleteCounts = chosen.some(key => key !== 'settings' && key !== 'startSettings' && !numbers(key));
  unconfirmed ||= incompleteCounts;
  let changed = false, issues = false;
  const rows: Row[] = [];
  for (const key of chosen) {
    const row: Row = { key, label: BACKUP_LABELS[key], text: '', ok: false };
    let error = key === 'settings' ? settingError || failure(errors?.[key]) : failure(errors?.[key]);
    if (!headerValid || error?.code === 'ROLLBACK_FAILED') {
      unconfirmed = true;
      error ||= nativeActionError(null, 'applyBackup');
      row.text = error.code === 'ROLLBACK_FAILED' ? error.message : '回执不完整，无法确认本类导入结果。请核对本机资料与备份。';
    } else if (key === 'settings') {
      row.ok = wire?.settingsRestored === true && !error;
      if (typeof wire?.settingsRestored !== 'boolean') unconfirmed = true;
      if (!row.ok) error ||= nativeActionError({ version: 1, code: 'SAVE_FAILED' }, 'applyBackup');
      row.text = row.ok ? '界面设置已提交' : `界面设置未完全恢复。${error?.message}`;
      changed ||= row.ok;
    } else if (key === 'startSettings') {
      // Never perform another write after an uncertain native commit.
      if (rollback || incompleteCounts) {
        unconfirmed = true;
        error ||= nativeActionError({ version: 1, code: rollback ? 'ROLLBACK_FAILED' : 'OPERATION_FAILED' }, 'applyBackup');
        row.text = '尚未替换首页。请先核对其他类别的导入结果。';
      } else {
        try { row.ok = !error && saveStart(wire?.startSettings); } catch { row.ok = false; }
        if (!row.ok) error ||= nativeActionError({ version: 1, code: 'SAVE_FAILED' }, 'applyBackup');
        row.text = row.ok ? '首页快捷网站与壁纸已恢复' : `首页设置未保存。${error?.message}`;
        changed ||= row.ok;
      }
    } else {
      const values = numbers(key);
      if (!values) {
        unconfirmed = true;
        error = nativeActionError(null, 'applyBackup');
        row.text = '回执计数不完整或不一致，结果待核对。请核对本机资料与备份。';
      } else {
        const { added, skipped, duplicates, capacity } = values;
        const failed = skipped - duplicates - capacity;
        if (!error && (failed || capacity)) error = nativeActionError({ version: 1,
          code: failed ? 'SAVE_FAILED' : 'CAPACITY_EXCEEDED' }, 'applyBackup');
        row.ok = !error;
        row.text = `新增 ${added}，跳过 ${skipped}（重复 ${duplicates}，容量不足 ${capacity}）`
          + (failed ? `，未写入 ${failed}` : '') + (error ? `；${error.message}` : '');
        changed ||= added > 0;
      }
    }
    if (error) row.code = error.code;
    issues ||= !row.ok;
    rows.push(row);
  }
  const outcome = unconfirmed ? 'unconfirmed' : issues ? changed ? 'partial' : 'failed' : 'complete';
  const title = { complete: '导入完成', partial: '导入部分完成', failed: '导入未完成', unconfirmed: '导入结果待核对' }[outcome];
  return { rows, outcome, title, message: `${title}：${rows.map(row => `${row.label}：${row.text}`).join('；')}。`,
    error: unconfirmed ? '请保留备份并核对本机资料，暂勿重复导入。'
      : issues ? '部分项目未完成。处理对应原因后，可重新选择文件；已导入的记录会去重，不会自动重试。' : undefined,
    retryAllowed: issues && !unconfirmed };
}
