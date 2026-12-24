const fs = require('node:fs/promises');
const { httpUrl } = require('../shared/core.cjs');

const MAX_BOOKMARKS = 2000;
const FILE_LIMIT = 2 * 1024 * 1024;
function checkRevision(received, expected) {
  if (received !== expected) throw new Error('列表已更新，请重新选择');
}
function text(value, limit, required = false) {
  if (typeof value !== 'string' || value.length > limit || /[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(value) || (required && !value.trim()))
    throw new Error('请检查收藏标题和文件夹名称');
  return value.trim();
}
function address(url) {
  if (typeof url !== 'string' || url.length > 8192 || !/^https?:\/\/[^/\\\s]/i.test(url) || /[\s\\\x00-\x1f\x7f-\x9f]/.test(url))
    throw new Error('收藏网址无效');
  if (/^https?:\/\/[^/?#]*@/i.test(url)) throw new Error('收藏网址无效');
  const canonical = httpUrl(url);
  if (/(^|\.)appassets\.androidplatform\.net$/.test(new URL(canonical).hostname.replace(/\.+$/, '')))
    throw new Error('不能导入内部页面');
  return canonical;
}
function fields({title,folder = ''}) {
  const name = text(folder,40);
  return { title: text(title,160,true), ...(name ? {folder:name} : {}) };
}
function edit(items, payload) {
  const pos = items.findIndex(b => b.url === payload.url);
  if (pos < 0) throw new Error('收藏不存在');
  const next = items.slice();
  next[pos] = { url: items[pos].url, time: items[pos].time, ...fields(payload) };
  return next;
}
function merge(items, records) {
  if (!Array.isArray(records) || !records.length || items.length + records.length > MAX_BOOKMARKS)
    throw new Error('请选择有效收藏，合计最多 2,000 条');
  const seen = new Set(items.map(b => new URL(b.url).href));
  const additions = records.map(row => {
    const url = address(row?.url);
    if (seen.has(url)) throw new Error('导入列表中有重复网址，请重新预览');
    seen.add(url);
    const time = row.time;
    if (!Number.isSafeInteger(time) || time < 1 || time > 8640000000000000) throw new Error('收藏时间无效');
    return { url, time, ...fields(row) };
  });
  return [...items, ...additions];
}
function removeRows(items, indices) {
  if (!Array.isArray(indices) || !indices.length || indices.length > items.length ||
      indices.some(i => !Number.isInteger(i) || i < 0 || i >= items.length)) throw new Error('请重新选择历史记录');
  const remove = new Set(indices);
  if (remove.size !== indices.length) throw new Error('重复的历史记录');
  return items.filter((_,index) => !remove.has(index));
}
function backup(items) {
  const bookmarks = items.map(({url,title,time,folder}) => ({url,title,time,...(folder ? {folder} : {})}));
  const bytes = Buffer.from(JSON.stringify({ format: 'mica-bookmarks-v1', bookmarks }));
  if (bytes.length > FILE_LIMIT) throw new Error('收藏备份超过 2 MiB，未写入文件');
  return bytes;
}
// File paths come only from a user-approved system dialog, never renderer IPC.
async function pick(dialog, owner) {
  const choice = await dialog.showOpenDialog(owner, { title: '导入收藏或书签', properties: ['openFile'], filters: [{ name: '收藏 JSON 或书签 HTML', extensions: ['json', 'html', 'htm'] }] });
  if (choice.canceled || !choice.filePaths.length) return null;
  const handle = await fs.open(choice.filePaths[0], 'r');
  try {
    const stat = await handle.stat();
    if (!stat.isFile() || stat.size > FILE_LIMIT) throw new Error('请选择不超过 2 MiB 的收藏或书签文件');
    const buffer = Buffer.alloc(stat.size + 1);
    let offset = 0;
    while (offset < buffer.length) {
      const {bytesRead} = await handle.read(buffer, offset, buffer.length - offset, offset);
      if (!bytesRead) break;
      offset += bytesRead;
    }
    if (offset !== stat.size) throw new Error('文件在读取时发生变化，请重试');
    return new TextDecoder('utf-8', {fatal:true}).decode(buffer.subarray(0,offset));
  } finally { await handle.close(); }
}
async function save(dialog, owner, items, stillCurrent) {
  const bytes = backup(items);
  const choice = await dialog.showSaveDialog(owner, { title: '导出全部收藏', defaultPath: 'Mica-bookmarks.json', filters: [{ name: 'Mica 收藏', extensions: ['json'] }] });
  if (choice.canceled || !choice.filePath) return null;
  if (!stillCurrent()) throw new Error('标签页或收藏已变化，请重新导出');
  if (!/\.json$/i.test(choice.filePath)) throw new Error('请使用 .json 文件名');
  // Never replace a profile or an existing backup with a partial write.
  try { await fs.writeFile(choice.filePath, bytes, { flag: 'wx', mode: 0o600 }); }
  catch (error) {
    if (error.code === 'EEXIST') throw new Error('文件已存在，请换一个文件名');
    throw new Error('无法写入收藏文件，请检查位置和可用空间');
  }
  return items.length;
}
module.exports = { checkRevision, edit, merge, removeRows, pick, save, backup };
