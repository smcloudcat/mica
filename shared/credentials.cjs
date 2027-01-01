const crypto = require('node:crypto');
const { httpUrl } = require('./core.cjs');
const { NativeActionError } = require('./action-errors.cjs');

const MAX_CREDENTIALS = 10000;
const MAX_VAULT_BYTES = 8 * 1024 * 1024;
const MAX_TIME = 8640000000000000;
const cleanLabel = (value, limit) => typeof value === 'string'
  ? value.replace(/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g, ' ').trim().slice(0, limit) : '';
function cleanSecret(value, limit, required) {
  if (typeof value !== 'string' || value.length > limit || /[\u0000-\u001f\u007f-\u009f]/.test(value) || (required && !value))
    throw new Error(required ? '请填写有效密码（不能包含控制字符）' : '密码字段无效');
  return value;
}
function cleanText(value, limit, trim = true) {
  if (value === undefined || value === null) return '';
  if (typeof value !== 'string' || value.length > limit || /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(value))
    throw new Error('密码记录文字字段无效');
  return trim ? value.trim() : value;
}
function cleanNote(value) {
  if (value === undefined || value === null) return '';
  if (typeof value !== 'string') throw new Error('密码备注无效');
  const note = value.replace(/\r\n?/g, '\n');
  if (note.length > 500 || /[\u0000-\u0009\u000b-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/.test(note))
    throw new Error('密码备注无效');
  return note.trim();
}
function credentialUrl(value) {
  try {
    const u = new URL(httpUrl(String(value ?? '')));
    if (u.href.length > 2048) throw new Error('url too long');
    u.hash = '';
    return u.href;
  } catch { throw new Error('密码对应网址必须是有效的 HTTP／HTTPS 地址'); }
}
function hostOf(url) {
  try { return new URL(url).hostname.toLowerCase().replace(/\.+$/, ''); } catch { return ''; }
}
function credentialOrigin(value) {
  try {
    const url = new URL(value);
    const local = url.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(url.hostname);
    return (url.protocol === 'https:' || local) && !url.username && !url.password ? url.origin : '';
  } catch { return ''; }
}
function publicCredential(row) {
  return {
    id: row.id,
    label: row.label || hostOf(row.url),
    url: row.url,
    host: hostOf(row.url),
    username: row.username,
    note: row.note || '',
    updated: row.updated,
  };
}
function publicList(items) {
  return Array.isArray(items) ? items.map(publicCredential) : [];
}
function validId(value) {
  return typeof value === 'string' && /^[a-zA-Z0-9-]{8,64}$/.test(value);
}
// Restored rows are sanitized strictly; any row missing a usable URL or password is dropped.
function normalizeVault(items) {
  if (!Array.isArray(items)) return [];
  const out = [];
  const ids = new Set();
  for (const row of items) {
    if (out.length >= MAX_CREDENTIALS || !row || typeof row !== 'object') continue;
    try {
      const url = credentialUrl(row.url);
      const password = cleanSecret(row.password, 512, true);
      const username = cleanText(row.username, 200, false);
      const note = cleanNote(row.note);
      const id = validId(row.id) && !ids.has(row.id) ? row.id : crypto.randomUUID();
      const updated = Number.isSafeInteger(row.updated) && row.updated > 0 && row.updated <= MAX_TIME ? row.updated : Date.now();
      ids.add(id);
      out.push({ id, url, label: cleanLabel(row.label, 80) || hostOf(url), username, password, note, updated });
    } catch {}
  }
  return out;
}
function upsertCredential(items, payload, options = {}) {
  if (!payload || typeof payload !== 'object') throw new Error('密码记录格式无效');
  const now = options.now ?? Date.now();
  const url = credentialUrl(payload.url);
  const label = cleanLabel(payload.label, 80) || hostOf(url);
  const username = cleanText(payload.username, 200, false);
  const note = cleanNote(payload.note);
  const current = Array.isArray(items) ? items : [];
  if (payload.id) {
    const pos = current.findIndex(row => row.id === payload.id);
    if (pos < 0) throw new Error('密码记录不存在或已删除');
    const password = payload.password === '' || payload.password === undefined
      ? current[pos].password
      : cleanSecret(payload.password, 512, true);
    const next = current.slice();
    next[pos] = { ...current[pos], url, label, username, note, password, updated: now };
    return next;
  }
  if (current.length >= MAX_CREDENTIALS) throw new Error(`密码本最多保存 ${MAX_CREDENTIALS} 条记录`);
  const password = cleanSecret(payload.password, 512, true);
  const id = typeof options.idFactory === 'function' ? options.idFactory() : crypto.randomUUID();
  return [{ id, url, label, username, password, note, updated: now }, ...current];
}
function removeCredentialById(items, id) {
  if (!validId(id)) throw new NativeActionError('INVALID_INPUT', '密码记录编号无效');
  const next = (Array.isArray(items) ? items : []).filter(row => row.id !== id);
  if (next.length === items.length) throw new NativeActionError('STALE_DOCUMENT', '密码记录不存在或已删除');
  return next;
}
module.exports = {
  MAX_CREDENTIALS,
  MAX_VAULT_BYTES,
  cleanSecret,
  credentialUrl,
  credentialOrigin,
  publicCredential,
  publicList,
  normalizeVault,
  upsertCredential,
  removeCredentialById,
};
