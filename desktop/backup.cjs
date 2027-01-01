const fs = require('node:fs');
const path = require('node:path');
const { MAX_BACKUP_BYTES } = require('../shared/backup.cjs');
const { NativeActionError, classifyActionError } = require('../shared/action-errors.cjs');

const PENDING_MS = 5 * 60 * 1000;
let pending = null; // { raw, token, expires } — never written to disk.

function filename(encrypted) {
  const d = new Date();
  const stamp = `${d.getFullYear()}${String(d.getMonth() + 1).padStart(2, '0')}${String(d.getDate()).padStart(2, '0')}`;
  return `Mica-backup-${stamp}${encrypted ? '-encrypted' : ''}.json`;
}
async function save(dialog, owner, encrypted) {
  const choice = await dialog.showSaveDialog(owner, {
    title: encrypted ? '导出加密完整备份' : '导出普通备份（不含密码）',
    defaultPath: filename(encrypted),
    filters: [{ name: 'Mica 备份 JSON', extensions: ['json'] }],
  });
  if (choice.canceled || !choice.filePath) return null;
  if (!/\.json$/i.test(choice.filePath)) throw new Error('请使用 .json 文件名');
  return choice.filePath;
}
function write(file, text) {
  const bytes = Buffer.byteLength(text, 'utf8');
  if (bytes > MAX_BACKUP_BYTES) throw new Error('备份文件超过 8 MiB');
  try { fs.writeFileSync(file, text, { flag: 'wx', mode: 0o600 }); }
  catch (error) {
    if (error.code === 'EEXIST') throw new Error('文件已存在，请换一个文件名');
    const code = classifyActionError(error);
    throw new NativeActionError(code === 'OPERATION_FAILED' ? 'SAVE_FAILED' : code, '无法写入备份文件，请检查位置和可用空间');
  }
  return { file: path.basename(file), bytes };
}
// 0.8.1：写文件改为异步 fs.promises，大备份不再同步占用主进程事件循环。
async function writeAsync(file, text) {
  const bytes = Buffer.byteLength(text, 'utf8');
  if (bytes > MAX_BACKUP_BYTES) throw new Error('备份文件超过 8 MiB');
  try { await fs.promises.writeFile(file, text, { flag: 'wx', mode: 0o600 }); }
  catch (error) {
    if (error.code === 'EEXIST') throw new Error('文件已存在，请换一个文件名');
    const code = classifyActionError(error);
    throw new NativeActionError(code === 'OPERATION_FAILED' ? 'SAVE_FAILED' : code, '无法写入备份文件，请检查位置和可用空间');
  }
  return { file: path.basename(file), bytes };
}
async function pick(dialog, owner) {
  const choice = await dialog.showOpenDialog(owner, {
    title: '选择 Mica 备份文件', properties: ['openFile'],
    filters: [{ name: 'Mica 备份 JSON', extensions: ['json'] }],
  });
  if (choice.canceled || !choice.filePaths.length) return null;
  const handle = await fs.promises.open(choice.filePaths[0], 'r');
  try {
    const stat = await handle.stat();
    if (!stat.isFile()) throw new NativeActionError('INVALID_INPUT', '请选择备份文件');
    if (stat.size > MAX_BACKUP_BYTES) throw new NativeActionError('CAPACITY_EXCEEDED', '请选择不超过 8 MiB 的备份文件');
    const buffer = Buffer.alloc(stat.size + 1);
    let offset = 0;
    while (offset < buffer.length) {
      const { bytesRead } = await handle.read(buffer, offset, buffer.length - offset, offset);
      if (!bytesRead) break;
      offset += bytesRead;
    }
    if (offset !== stat.size) throw new Error('文件在读取时发生变化，请重试');
    return new TextDecoder('utf-8', { fatal: true }).decode(buffer.subarray(0, offset));
  } finally { await handle.close(); }
}
function stash(raw) {
  clear();
  const token = require('node:crypto').randomUUID();
  pending = { raw, token, expires: Date.now() + PENDING_MS };
  return token;
}
function take(token, consume = false) {
  if (!pending || !token || token !== pending.token || Date.now() > pending.expires)
    throw new NativeActionError('STALE_DOCUMENT', '备份选择已过期，请重新选择文件');
  const raw = pending.raw;
  if (consume) clear();
  return raw;
}
function clear() { pending = null; }
module.exports = { filename, save, write, writeAsync, pick, stash, take, clear };
