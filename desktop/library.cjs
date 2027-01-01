const fs = require('node:fs/promises');
const path = require('node:path');
const { NativeActionError } = require('../shared/action-errors.cjs');
const { httpUrl } = require('../shared/core.cjs');
const { parseChromeBookmarks, CHROME_BOOKMARKS_BYTES } = require('../shared/chrome-bookmarks.mjs');

const MAX_BOOKMARKS = 2000;
const FILE_LIMIT = 2 * 1024 * 1024;
function checkRevision(received, expected) {
  if (received !== expected) throw new NativeActionError('STALE_DOCUMENT', '列表已更新，请重新选择');
}
function text(value, limit, required = false) {
  if (typeof value !== 'string' || value.length > limit || /[\x00-\x1f\x7f-\x9f\u202a-\u202e\u2066-\u2069]/.test(value) || (required && !value.trim()))
    throw new NativeActionError('INVALID_INPUT', '请检查收藏标题和文件夹名称');
  return value.trim();
}
function address(url) {
  if (typeof url !== 'string' || url.length > 8192 || !/^https?:\/\/[^/\\\s]/i.test(url) || /[\s\\\x00-\x1f\x7f-\x9f]/.test(url))
    throw new NativeActionError('INVALID_INPUT', '收藏网址无效');
  if (/^https?:\/\/[^/?#]*@/i.test(url)) throw new NativeActionError('INVALID_INPUT', '收藏网址无效');
  let canonical;
  try { canonical = httpUrl(url); } catch { throw new NativeActionError('INVALID_INPUT', '收藏网址无效'); }
  if (/(^|\.)appassets\.androidplatform\.net$/.test(new URL(canonical).hostname.replace(/\.+$/, '')))
    throw new NativeActionError('INVALID_INPUT', '不能导入内部页面');
  return canonical;
}
function fields({title,folder = ''}) {
  const name = text(folder,40);
  return { title: text(title,160,true), ...(name ? {folder:name} : {}) };
}
function edit(items, payload) {
  const pos = items.findIndex(b => b.url === payload.url);
  if (pos < 0) throw new NativeActionError('STALE_DOCUMENT', '收藏不存在');
  const next = items.slice();
  next[pos] = { url: items[pos].url, time: items[pos].time, ...fields(payload) };
  return next;
}
function merge(items, records) {
  if (!Array.isArray(records) || !records.length) throw new NativeActionError('INVALID_INPUT', '请选择有效收藏');
  if (items.length + records.length > MAX_BOOKMARKS) throw new NativeActionError('CAPACITY_EXCEEDED', '合计最多 2,000 条');
  const seen = new Set(items.map(b => new URL(b.url).href));
  const additions = records.map(row => {
    const url = address(row?.url);
    if (seen.has(url)) throw new NativeActionError('STALE_DOCUMENT', '导入列表中有重复网址，请重新预览');
    seen.add(url);
    const time = row.time;
    if (!Number.isSafeInteger(time) || time < 1 || time > 8640000000000000) throw new NativeActionError('INVALID_INPUT', '收藏时间无效');
    return { url, time, ...fields(row) };
  });
  return [...items, ...additions];
}
function selectedByUrls(items, urls) {
  if (!Array.isArray(urls) || !urls.length || urls.length > MAX_BOOKMARKS ||
      urls.some(u => typeof u !== 'string' || !u || u.length > 8192)) throw new NativeActionError('INVALID_INPUT', '请重新选择收藏');
  const wanted = new Set(urls);
  if (wanted.size !== urls.length) throw new NativeActionError('INVALID_INPUT', '收藏选择重复，请重新选择');
  const found = items.filter(b => wanted.has(b.url));
  if (found.length !== wanted.size) throw new NativeActionError('STALE_DOCUMENT', '部分收藏已不存在，请重新选择');
  return found;
}
function removeByUrls(items, urls) {
  const wanted = new Set(selectedByUrls(items, urls).map(b => b.url));
  return items.filter(b => !wanted.has(b.url));
}
function moveByUrls(items, urls, folder) {
  const name = text(folder ?? '', 40);
  const wanted = new Set(selectedByUrls(items, urls).map(b => b.url));
  return items.map(b => {
    if (!wanted.has(b.url)) return b;
    const { folder: _old, ...rest } = b;
    return name ? { ...rest, folder: name } : rest;
  });
}
function removeRows(items, indices, label = '历史记录') {
  if (!Array.isArray(indices) || !indices.length || indices.length > items.length ||
      indices.some(i => !Number.isInteger(i) || i < 0 || i >= items.length)) throw new Error(`请重新选择${label}`);
  const remove = new Set(indices);
  if (remove.size !== indices.length) throw new Error(`重复的${label}`);
  return items.filter((_,index) => !remove.has(index));
}
function backup(items) {
  const bookmarks = items.map(({url,title,time,folder}) => ({url,title,time,...(folder ? {folder} : {})}));
  const bytes = Buffer.from(JSON.stringify({ format: 'mica-bookmarks-v1', bookmarks }));
  if (bytes.length > FILE_LIMIT) throw new NativeActionError('CAPACITY_EXCEEDED', '收藏备份超过 2 MiB，未写入文件');
  return bytes;
}
// File paths come only from a user-approved system dialog, never renderer IPC.
async function pick(dialog, owner) {
  const choice = await dialog.showOpenDialog(owner, { title: '导入收藏或书签', properties: ['openFile'], filters: [{ name: '收藏 JSON 或书签 HTML', extensions: ['json', 'html', 'htm'] }] });
  if (choice.canceled || !choice.filePaths.length) return null;
  const handle = await fs.open(choice.filePaths[0], 'r');
  try {
    const stat = await handle.stat();
    if (!stat.isFile()) throw new NativeActionError('INVALID_INPUT', '请选择收藏或书签文件');
    if (stat.size > FILE_LIMIT) throw new NativeActionError('CAPACITY_EXCEEDED', '请选择不超过 2 MiB 的收藏或书签文件');
    const buffer = Buffer.alloc(stat.size + 1);
    let offset = 0;
    while (offset < buffer.length) {
      const {bytesRead} = await handle.read(buffer, offset, buffer.length - offset, offset);
      if (!bytesRead) break;
      offset += bytesRead;
    }
    if (offset !== stat.size) throw new NativeActionError('STALE_DOCUMENT', '文件在读取时发生变化，请重试');
    try { return new TextDecoder('utf-8', {fatal:true}).decode(buffer.subarray(0,offset)); }
    catch { throw new NativeActionError('INVALID_INPUT', '请选择 UTF-8 收藏文件'); }
  } finally { await handle.close(); }
}
async function save(dialog, owner, items, stillCurrent) {
  const bytes = backup(items);
  const choice = await dialog.showSaveDialog(owner, { title: '导出全部收藏', defaultPath: 'Mica-bookmarks.json', filters: [{ name: 'Mica 收藏', extensions: ['json'] }] });
  if (choice.canceled || !choice.filePath) return null;
  if (!stillCurrent()) throw new NativeActionError('STALE_DOCUMENT', '标签页或收藏已变化，请重新导出');
  if (!/\.json$/i.test(choice.filePath)) throw new Error('请使用 .json 文件名');
  // Never replace a profile or an existing backup with a partial write.
  try { await fs.writeFile(choice.filePath, bytes, { flag: 'wx', mode: 0o600 }); }
  catch (error) {
    if (error.code === 'EEXIST') throw new NativeActionError('INVALID_INPUT', '文件已存在，请换一个文件名');
    throw error;
  }
  return items.length;
}
// Read-only discovery of installed Chrome/Edge Bookmarks JSON. Never writes to
// the source browser profile or follows symlinks outside the known user data root.
async function chromeCandidates(localAppData) {
  if (typeof localAppData !== 'string' || !localAppData) return [];
  const roots = [
    { label: 'Chrome', dir: path.join(localAppData, 'Google', 'Chrome', 'User Data') },
    { label: 'Edge', dir: path.join(localAppData, 'Microsoft', 'Edge', 'User Data') },
  ];
  const profiles = ['Default', ...Array.from({ length: 9 }, (_, i) => `Profile ${i + 1}`)];
  const found = [];
  for (const root of roots) {
    for (const profile of profiles) {
      const file = path.join(root.dir, profile, 'Bookmarks');
      try {
        const stat = await fs.lstat(file);
        if (!stat.isFile() || stat.size === 0 || stat.size > CHROME_BOOKMARKS_BYTES) continue;
        found.push({ name: root.label, profile, file, size: stat.size, mtime: stat.mtimeMs });
      } catch {}
    }
  }
  return found.sort((a, b) => b.mtime - a.mtime || b.size - a.size);
}
async function readChromeBookmarks(localAppData) {
  for (const candidate of await chromeCandidates(localAppData)) {
    try {
      const handle = await fs.open(candidate.file, 'r');
      let raw;
      try {
        const stat = await handle.stat();
        if (!stat.isFile() || stat.size > CHROME_BOOKMARKS_BYTES) continue;
        const buffer = Buffer.alloc(stat.size + 1);
        let offset = 0;
        while (offset < buffer.length) {
          const { bytesRead } = await handle.read(buffer, offset, buffer.length - offset, offset);
          if (!bytesRead) break;
          offset += bytesRead;
        }
        if (offset !== stat.size) continue;
        raw = new TextDecoder('utf-8', { fatal: true }).decode(buffer.subarray(0, offset));
      } finally { await handle.close(); }
      const parsed = parseChromeBookmarks(raw);
      if (parsed.records.length) return { name: candidate.name, profile: candidate.profile, ...parsed };
    } catch {}
  }
  return null;
}
module.exports = { checkRevision, edit, merge, removeRows, removeByUrls, moveByUrls, pick, save, backup, chromeCandidates, readChromeBookmarks };
