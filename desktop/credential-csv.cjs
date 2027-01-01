const fs = require('node:fs/promises');
const { TextDecoder } = require('node:util');
const { MAX_CSV_BYTES, planCredentialCsv, credentialCsvSummary } = require('../shared/credential-csv.cjs');
const { NativeActionError } = require('../shared/action-errors.cjs');

function csvFailure(reason, fallback, message) {
  const code = reason instanceof NativeActionError ? reason.code : reason?.code === 'ENOSPC' ? 'DISK_FULL' :
    ['EACCES', 'EPERM'].includes(reason?.code) ? 'PERMISSION_DENIED' : fallback;
  return new NativeActionError(code, message, { cause: reason });
}

async function readCredentialCsv(file) {
  let handle;
  try {
    if (typeof file !== 'string' || file.startsWith('\\\\')) throw new Error();
    if (!(await fs.lstat(file)).isFile()) throw new Error();
    handle = await fs.open(file, 'r');
    const stat = await handle.stat();
    if (!stat.isFile()) throw new Error();
    if (stat.size > MAX_CSV_BYTES) throw new NativeActionError('CAPACITY_EXCEEDED', '密码 CSV 不能超过 2 MiB');
    const chunks = []; let size = 0;
    for await (const chunk of handle.createReadStream({ autoClose: false })) {
      size += chunk.length;
      if (size > MAX_CSV_BYTES) throw new NativeActionError('CAPACITY_EXCEEDED', '密码 CSV 不能超过 2 MiB');
      chunks.push(chunk);
    }
    return new TextDecoder('utf-8', { fatal: true }).decode(Buffer.concat(chunks));
  } catch (reason) { throw csvFailure(reason, 'INVALID_INPUT', '无法读取密码 CSV，请选择 2 MiB 以内的 UTF-8 本机 CSV 文件'); }
  finally { await handle?.close(); }
}

class CredentialCsvImport {
  busy = false;
  async run({ dialog, window, current, unchanged, commit }) {
    if (this.busy) throw new NativeActionError('INVALID_INPUT', '请先完成当前密码导入');
    this.busy = true;
    const check = () => { if (!unchanged()) throw new NativeActionError('STALE_DOCUMENT', '标签页或密码本已变化，请重新导入'); };
    try {
      check();
      const choice = await dialog.showOpenDialog(window, { title: '导入 Chrome 密码 CSV',
        properties: ['openFile'], filters: [{ name: 'Chrome 密码 CSV', extensions: ['csv'] }] });
      if (choice.canceled || !choice.filePaths?.[0]) return null;
      check();
      const text = await readCredentialCsv(choice.filePaths[0]);
      check();
      const plan = planCredentialCsv(text, current);
      const { response } = await dialog.showMessageBox(window, { type: 'question', title: '导入密码',
        message: credentialCsvSummary(plan.counts),
        detail: '同一网站来源、同一用户名的已有记录不会覆盖；冲突密码保留本机值。确认后使用系统加密保存。CSV 本身是明文，请在导入后妥善删除或保管。',
        buttons: plan.counts.added ? ['取消', '导入并加密保存'] : ['关闭'], defaultId: 0, cancelId: 0, noLink: true });
      check();
      if (!plan.counts.added) return plan.counts;
      if (response !== 1) return null;
      try { commit(plan.rows); }
      catch (reason) { throw csvFailure(reason, 'SAVE_FAILED', '密码保存失败，未导入任何记录；请检查本机加密服务及可用空间'); }
      return plan.counts;
    } finally { this.busy = false; }
  }
}

module.exports = { CredentialCsvImport, readCredentialCsv };
