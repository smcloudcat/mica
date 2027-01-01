const errors = {
  OPERATION_FAILED: ['操作未完成，请重试。', true],
  INVALID_INPUT: ['输入内容或文件格式无效，请检查后重试。', false],
  DECRYPT_FAILED: ['解密未完成，请检查口令与文件格式后重试。', true],
  VAULT_LOCKED: ['本机加密服务不可用或资料已锁定。请先备份，检查系统加密后重试。', false],
  CAPACITY_EXCEEDED: ['已超过文件大小或记录数量限制，请减少本次内容后重试。', false],
  STALE_DOCUMENT: ['页面或资料已更新，请在当前页面重新操作。', true],
  NETWORK_BLOCKED: ['代理保护正在阻止请求。请检查连接；不会自动改用直连。', true],
  NETWORK_FAILED: ['网络请求未完成，请检查网络或代理连接后重试。', true],
  TIMEOUT: ['操作超时，请检查网络或系统选择器后重试。', true],
  PERMISSION_DENIED: ['系统未允许此操作，请检查权限或保存位置后重试。', false],
  DISK_FULL: ['存储空间不足，未能完成保存。请释放空间后重试。', true],
  SAVE_FAILED: ['文件未能保存，请检查存储空间和权限后重试。', true],
  ROLLBACK_FAILED: ['资料写入失败且未能完整回滚。请保留备份并核对资料，不要重复覆盖。', false],
  BRIDGE_UNAVAILABLE: ['应用连接暂不可用，请稍后重试；持续失败时正常退出并重新打开。', true],
} as const;
export type ActionErrorCode = keyof typeof errors;

export class ActionError extends Error {
  readonly code: ActionErrorCode;
  readonly action: string;
  readonly retryable: boolean;
  constructor(code: ActionErrorCode, action: string) {
    super(errors[code][0]);
    this.name = 'ActionError'; this.code = code; this.action = action; this.retryable = errors[code][1];
  }
}

export function nativeActionError(value: unknown, action = ''): ActionError {
  const row = value && typeof value === 'object' ? value as { version?: unknown; code?: unknown } : {};
  const code = row.version === 1 && typeof row.code === 'string' && Object.hasOwn(errors, row.code)
    ? row.code as ActionErrorCode : 'OPERATION_FAILED';
  return new ActionError(code, action);
}

export function actionError(reason: unknown, action = ''): ActionError {
  if (reason instanceof ActionError) return reason;
  const object = reason && typeof reason === 'object' ? reason as { message?: unknown; code?: unknown } : {};
  const message = (typeof object.message === 'string' ? object.message : typeof reason === 'string' ? reason : '').slice(0, 4096);
  // Electron's contextBridge does not reliably preserve custom Error fields.
  if (message.startsWith('MICA_ACTION_ERROR_V1:'))
    return nativeActionError({ version: 1, code: message.slice('MICA_ACTION_ERROR_V1:'.length) }, action);
  const code = typeof object.code === 'string' ? object.code : '';
  let kind: ActionErrorCode;
  if (/未能.*回滚|回滚.*失败/.test(message)) kind = 'ROLLBACK_FAILED';
  else if (code === 'ENOSPC' || /ENOSPC|磁盘.*(不足|已满)|空间不足|disk full|no space/i.test(message)) kind = 'DISK_FULL';
  else if (/加密.*(不可用|锁定)|密码[本库].*锁定|无法解密.*密码[本库]/.test(message)) kind = 'VAULT_LOCKED';
  else if (/解密|口令.*(错误|不正确)|密码.*(不正确|错误)|incorrect password|decrypt/i.test(message)) kind = 'DECRYPT_FAILED';
  else if (/代理保护|已阻止直连|代理.*拦截|保护.*仅.*粘贴|NETWORK_BLOCKED/.test(message)) kind = 'NETWORK_BLOCKED';
  else if (/已切换|已关闭|已更新|过期|页面.*变化|网页.*变化|stale/i.test(message)) kind = 'STALE_DOCUMENT';
  else if (/上限|超出|超过|过大|小于.*(?:MiB|MB)|最多|too large|capacity/i.test(message)) kind = 'CAPACITY_EXCEEDED';
  else if (code === 'ETIMEDOUT' || /超时|timed? ?out|timeout/i.test(message)) kind = 'TIMEOUT';
  else if (['EACCES', 'EPERM'].includes(code) || /EACCES|EPERM|权限|permission denied|access denied/i.test(message)) kind = 'PERMISSION_DENIED';
  else if (/bridge unavailable|postMessage|context.*destroyed|render.*gone/i.test(message)) kind = 'BRIDGE_UNAVAILABLE';
  else if (/ENOTFOUND|ECONN|ERR_(?:INTERNET|NAME|CONNECTION|NETWORK)|failed to fetch|fetch failed|HTTP [45]\d\d|网络|DNS|连接失败|无法连接|请求失败/i.test(message)) kind = 'NETWORK_FAILED';
  else if (/写入.*失败|无法保存|保存失败|未保存|rename|write failed/i.test(message)) kind = 'SAVE_FAILED';
  else if (/无效|格式|请选择|请填写|不支持|不能|invalid|unsupported/i.test(message)) kind = 'INVALID_INPUT';
  else kind = 'OPERATION_FAILED';
  return new ActionError(kind, action);
}

export type ActionAttempt = { action: string; context: string; sequence: number };
export type ActionFailure = ActionAttempt & { error: ActionError };

export function successfulAction(current: ActionFailure | null, attempt: ActionAttempt): ActionFailure | null {
  return current && current.context === attempt.context && current.action === attempt.action &&
    current.sequence <= attempt.sequence ? null : current;
}
