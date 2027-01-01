const CODES = Object.freeze(['OPERATION_FAILED', 'INVALID_INPUT', 'DECRYPT_FAILED', 'VAULT_LOCKED',
  'CAPACITY_EXCEEDED', 'STALE_DOCUMENT', 'NETWORK_BLOCKED', 'NETWORK_FAILED', 'TIMEOUT',
  'PERMISSION_DENIED', 'DISK_FULL', 'SAVE_FAILED', 'ROLLBACK_FAILED', 'BRIDGE_UNAVAILABLE']);
const known = code => typeof code === 'string' && CODES.includes(code);

class NativeActionError extends Error {
  constructor(code, message = code, options) {
    super(message, options);
    this.name = 'NativeActionError';
    this.code = known(code) ? code : 'OPERATION_FAILED';
  }
}

function classifyActionError(reason) {
  // Only locally constructed failures carry authoritative domain codes.
  const seen = new Set();
  for (let error = reason; error && typeof error === 'object' && seen.size < 8 && !seen.has(error); error = error.cause) {
    seen.add(error);
    if (error instanceof NativeActionError) return error.code;
  }
  const message = String(typeof reason === 'string' ? reason : reason?.message || '').slice(0, 4096);
  const code = reason?.code;
  if (/未能.*回滚|回滚.*失败/.test(message)) return 'ROLLBACK_FAILED';
  if (code === 'ENOSPC' || /ENOSPC|磁盘.*(不足|已满)|空间不足|disk full|no space/i.test(message)) return 'DISK_FULL';
  if (/加密.*(不可用|锁定)|密码[本库].*锁定|无法解密.*密码[本库]/.test(message)) return 'VAULT_LOCKED';
  if (/解密|口令.*(错误|不正确)|密码.*(不正确|错误)|incorrect password|decrypt/i.test(message)) return 'DECRYPT_FAILED';
  if (/代理保护|已阻止直连|代理.*拦截|保护.*仅.*粘贴|NETWORK_BLOCKED/.test(message)) return 'NETWORK_BLOCKED';
  if (/已切换|已关闭|已更新|过期|页面.*变化|网页.*变化|stale/i.test(message)) return 'STALE_DOCUMENT';
  if (/上限|超出|超过|过大|小于.*(?:MiB|MB)|最多|too large|capacity/i.test(message)) return 'CAPACITY_EXCEEDED';
  if (code === 'ETIMEDOUT' || /超时|timed? ?out|timeout/i.test(message)) return 'TIMEOUT';
  if (['EACCES', 'EPERM'].includes(code) || /EACCES|EPERM|权限|permission denied|access denied/i.test(message)) return 'PERMISSION_DENIED';
  if (/bridge unavailable|postMessage|context.*destroyed|render.*gone/i.test(message)) return 'BRIDGE_UNAVAILABLE';
  if (/ENOTFOUND|ECONN|ERR_(?:INTERNET|NAME|CONNECTION|NETWORK)|failed to fetch|fetch failed|HTTP [45]\d\d|网络|DNS|连接失败|无法连接|请求失败/i.test(message)) return 'NETWORK_FAILED';
  if (/写入.*失败|无法保存|保存失败|未保存|rename|write failed/i.test(message)) return 'SAVE_FAILED';
  if (/无效|格式|请选择|请填写|不支持|不能|invalid|unsupported/i.test(message)) return 'INVALID_INPUT';
  return 'OPERATION_FAILED';
}

// Never serialize native messages, causes, stack traces, URLs or file paths.
const encodeActionError = reason => ({ version: 1, code: classifyActionError(reason) });
const decodeActionError = value => new NativeActionError(
  value && value.version === 1 && known(value.code) ? value.code : 'OPERATION_FAILED');
module.exports = { CODES, NativeActionError, classifyActionError, encodeActionError, decodeActionError };
