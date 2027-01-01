const crypto = require('node:crypto');
const { NativeActionError } = require('./action-errors.cjs');
const { httpUrl } = require('./core.cjs');
const { cleanQuery, MAX_HISTORY, MAX_SEARCH_QUERIES } = require('./history.cjs');
const { normalizeVault, MAX_CREDENTIALS } = require('./credentials.cjs');

const BACKUP_FORMAT = 'mica-backup-v2';
const ENCRYPTED_FORMAT = 'mica-encrypted-backup-v1';
const MAX_BACKUP_BYTES = 8 * 1024 * 1024;
const MAX_PLAIN_BYTES = 6 * 1024 * 1024;
const ITERATIONS = 120000;
const MIN_PASSPHRASE = 8;
const MAX_PASSPHRASE = 128;
const CATEGORIES = ['bookmarks', 'history', 'searchQueries', 'credentials', 'scripts', 'settings', 'startSettings'];
const SETTINGS_KEYS = new Set([
  'theme', 'connections', 'searchEngine', 'searchTemplate', 'downloadLimit', 'restoreSession',
  'developerMode', 'dns', 'autoSleep', 'autoSleepMinutes', 'sleepAllow', 'edgeSwipe', 'autoHide', 'bookmarkBar',
]);
const folds = (s) => String(s).normalize('NFKC').toLowerCase();
const clean = (value, max) => typeof value === 'string'
  ? value.replace(/[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g, ' ').trim().slice(0, max)
  : '';
const validTime = (t) => Number.isSafeInteger(t) && t > 0 && t <= 8640000000000000;
const validScriptId = (id) => typeof id === 'string' && /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i.test(id);
function canonicalUrl(value) {
  // Hash routes and chapter anchors are distinct destinations, not tracking noise.
  const raw = String(value);
  if (raw.length > 8192) throw new Error('网址过长');
  return httpUrl(raw);
}

function checkPassphrase(value) {
  if (typeof value !== 'string' || value.length < MIN_PASSPHRASE || value.length > MAX_PASSPHRASE)
    throw new NativeActionError('INVALID_INPUT', `备份口令须为 ${MIN_PASSPHRASE}–${MAX_PASSPHRASE} 个字符`);
  return value;
}

function normalizeCategory(rows, kind, limit) {
  if (!Array.isArray(rows)) return [];
  const out = [];
  const seen = new Set();
  // Choose the newest entry before de-duplication and truncation, even for unordered files.
  const timeOf = row => validTime(row?.time) ? row.time : 0;
  const ordered = kind === 'history' || kind === 'searchQueries'
    ? rows.slice().sort((a, b) => timeOf(b) - timeOf(a)) : rows;
  for (const row of ordered) {
    if (out.length >= limit) break;
    if (!row || typeof row !== 'object') continue;
    try {
      if (kind === 'bookmarks' || kind === 'history') {
        if (String(row.url).length > 8192) continue;
        const url = canonicalUrl(row.url);
        if (seen.has(url)) continue;
        seen.add(url);
        const item = { url, title: clean(row.title, 160), time: validTime(row.time) ? row.time : Date.now() };
        if (kind === 'bookmarks') {
          const folder = clean(row.folder, 40);
          if (folder) item.folder = folder;
        } else {
          const visits = Number.isSafeInteger(row.visits) ? Math.max(1, Math.min(100000, row.visits)) : 1;
          item.visits = visits;
        }
        out.push(item);
      } else if (kind === 'searchQueries') {
        const text = cleanQuery(row.text);
        if (!text || !validTime(row.time)) continue;
        const key = folds(text);
        if (seen.has(key)) continue;
        seen.add(key);
        out.push({ text, time: row.time });
      } else if (kind === 'credentials') {
        // Handled in bulk below via normalizeVault.
      } else if (kind === 'scripts') {
        if (!validScriptId(row.id) || typeof row.source !== 'string' || !row.source || Buffer.byteLength(row.source, 'utf8') > 256 * 1024) continue;
        const id = row.id.toLowerCase();
        if (seen.has(id)) continue;
        seen.add(id);
        const item = { id, enabled: row.enabled === true, source: row.source };
        const stored = row.requireData ?? row.requires;
        if (Array.isArray(stored) && stored.length <= 6) {
          const requires = stored.filter(r => r && typeof r.url === 'string' && /^https:\/\//i.test(r.url)
            && typeof r.sha256 === 'string' && /^[0-9a-f]{64}$/i.test(r.sha256) && typeof r.source === 'string')
            .map(({ url, source, sha256 }) => ({ url, source, sha256 }));
          if (requires.length) item.requires = requires;
        }
        out.push(item);
      }
    } catch {}
  }
  return out;
}

function normalizeSettings(value) {
  if (!value || typeof value !== 'object') return {};
  const out = {};
  for (const key of SETTINGS_KEYS) {
    const v = value[key];
    if (v === undefined || v === null) continue;
    if (key === 'theme' && ['light', 'dark', 'system'].includes(v)) out.theme = v;
    else if (key === 'connections' && [2, 4, 8, 16].includes(v)) out.connections = v;
    else if (key === 'searchEngine' && ['bing', 'duckduckgo', 'custom'].includes(v)) out.searchEngine = v;
    else if (key === 'searchTemplate' && typeof v === 'string' && v.length <= 2048) out.searchTemplate = v;
    else if (key === 'downloadLimit' && Number.isSafeInteger(v) && v >= 0) out.downloadLimit = v;
    else if (['restoreSession', 'developerMode', 'autoSleep', 'edgeSwipe', 'autoHide', 'bookmarkBar'].includes(key) && typeof v === 'boolean') out[key] = v;
    else if (key === 'dns' && typeof v === 'string' && v.length <= 200) out.dns = v;
    else if (key === 'autoSleepMinutes' && [5, 15, 30, 60].includes(v)) out.autoSleepMinutes = v;
    else if (key === 'sleepAllow' && Array.isArray(v) && v.length <= 256 && v.every(x => typeof x === 'string' && x.length <= 253)) out.sleepAllow = v;
  }
  return out;
}

function normalizeStartSettings(value) {
  if (!value || typeof value !== 'object') return null;
  const layout = value.layout === 'compact' ? 'compact' : 'standard';
  const wall = value.wallpaper;
  const wallpaper = wall && (['mountain', 'tide', 'dusk'].includes(wall.kind)
    || (wall.kind === 'custom' && typeof wall.image === 'string' && wall.image.startsWith('data:image/jpeg;base64,') && wall.image.length <= 700000))
    ? (wall.kind === 'custom' ? { kind: 'custom', image: wall.image } : { kind: wall.kind }) : { kind: 'mountain' };
  const links = Array.isArray(value.links) ? value.links.slice(0, 12).map(row => {
    try { return { name: clean(row?.name, 40), url: httpUrl(String(row?.url)) }; } catch { return null; }
  }).filter(Boolean) : [];
  return { layout, wallpaper, links };
}

// Assemble the portable plain JSON payload. Credentials are only included in
// encrypted backups, so a plaintext file can never leak stored passwords.
function buildBackup(doc, { encrypted = false } = {}) {
  const data = {
    format: BACKUP_FORMAT,
    version: typeof doc.version === 'string' ? doc.version.slice(0, 32) : '',
    exported: validTime(doc.exported) ? doc.exported : Date.now(),
    bookmarks: normalizeCategory(doc.bookmarks, 'bookmarks', 2000),
    history: normalizeCategory(doc.history, 'history', MAX_HISTORY),
    searchQueries: normalizeCategory(doc.searchQueries, 'searchQueries', MAX_SEARCH_QUERIES),
    credentials: encrypted ? normalizeVault(doc.credentials).map(({ id, label, url, username, password, note, updated }) =>
      ({ id, label, url, username, password, note, updated })) : [],
    scripts: normalizeCategory(doc.scripts, 'scripts', 50),
    settings: normalizeSettings(doc.settings),
    startSettings: normalizeStartSettings(doc.startSettings),
  };
  const text = JSON.stringify(data);
  if (Buffer.byteLength(text, 'utf8') > MAX_PLAIN_BYTES) throw new Error('备份内容过大，请先清理历史或脚本');
  return data;
}

// Keep only the categories the user picked for export. An omitted list keeps
// every category (older callers); an empty or unknown-only list keeps nothing.
function exportDocument(doc, categories) {
  const pick = new Set(Array.isArray(categories)
    ? categories.filter(k => CATEGORIES.includes(k)) : CATEGORIES);
  return {
    ...doc,
    bookmarks: pick.has('bookmarks') ? doc.bookmarks : [],
    history: pick.has('history') ? doc.history : [],
    searchQueries: pick.has('searchQueries') ? doc.searchQueries : [],
    credentials: pick.has('credentials') ? doc.credentials : [],
    scripts: pick.has('scripts') ? doc.scripts : [],
    settings: pick.has('settings') ? doc.settings : {},
    startSettings: pick.has('startSettings') ? doc.startSettings : null,
  };
}

function encryptBackup(plain, passphrase) {
  checkPassphrase(passphrase);
  const bytes = Buffer.from(typeof plain === 'string' ? plain : JSON.stringify(plain), 'utf8');
  if (bytes.length > MAX_PLAIN_BYTES) throw new Error('备份内容过大');
  const salt = crypto.randomBytes(16);
  const iv = crypto.randomBytes(12);
  const key = crypto.pbkdf2Sync(passphrase, salt, ITERATIONS, 32, 'sha256');
  const cipher = crypto.createCipheriv('aes-256-gcm', key, iv);
  // AES-GCM appends the 16-byte authentication tag to the ciphertext, matching Android Cipher.doFinal.
  const body = Buffer.concat([cipher.update(bytes), cipher.final(), cipher.getAuthTag()]);
  const container = JSON.stringify({
    format: ENCRYPTED_FORMAT, kdf: 'PBKDF2-HMAC-SHA256', iterations: ITERATIONS,
    salt: salt.toString('base64'), iv: iv.toString('base64'),
    data: body.toString('base64'),
  });
  if (Buffer.byteLength(container, 'utf8') > MAX_BACKUP_BYTES) throw new Error('加密备份文件超过 8 MiB');
  return container;
}

function decryptBackup(raw, passphrase) {
  checkPassphrase(passphrase);
  let container;
  try { container = JSON.parse(raw); } catch { throw new Error('备份文件不是有效的 JSON'); }
  if (!container || container.format !== ENCRYPTED_FORMAT || container.kdf !== 'PBKDF2-HMAC-SHA256'
    || container.iterations !== ITERATIONS || typeof container.salt !== 'string' || typeof container.iv !== 'string'
    || typeof container.data !== 'string' || (container.tag !== undefined && container.tag !== ''))
    throw new Error('备份文件格式不受支持');
  const salt = Buffer.from(container.salt, 'base64'), iv = Buffer.from(container.iv, 'base64');
  const combined = Buffer.from(container.data, 'base64');
  if (salt.length !== 16 || iv.length !== 12 || combined.length < 16 || combined.length > MAX_PLAIN_BYTES + 16)
    throw new Error('备份文件已损坏或被篡改');
  const tag = combined.subarray(combined.length - 16), body = combined.subarray(0, combined.length - 16);
  const key = crypto.pbkdf2Sync(passphrase, salt, ITERATIONS, 32, 'sha256');
  const decipher = crypto.createDecipheriv('aes-256-gcm', key, iv);
  decipher.setAuthTag(tag);
  let text;
  try { text = Buffer.concat([decipher.update(body), decipher.final()]).toString('utf8'); }
  catch { throw new NativeActionError('DECRYPT_FAILED', '备份口令错误或文件已损坏'); }
  return validateBackupDocument(text, true);
}

function validateBackupDocument(text, allowCredentials = false) {
  if (Buffer.byteLength(text, 'utf8') > MAX_PLAIN_BYTES) throw new Error('备份内容过大');
  let doc;
  try { doc = JSON.parse(text); } catch { throw new Error('备份内容不是有效的 JSON'); }
  if (!doc || doc.format !== BACKUP_FORMAT) throw new Error('不是 Mica 备份文件');
  if (!allowCredentials && Array.isArray(doc.credentials) && doc.credentials.length) throw new Error('明文备份包含密码记录，已拒绝导入');
  const data = buildBackup(doc, { encrypted: true });
  if (!allowCredentials) data.credentials = [];
  return data;
}

function parseBackup(raw, passphrase) {
  if (typeof raw !== 'string' || Buffer.byteLength(raw, 'utf8') > MAX_BACKUP_BYTES) throw new Error('备份文件超过 8 MiB 或格式无效');
  const trimmed = raw.trimStart();
  let head;
  try { head = JSON.parse(trimmed); } catch { throw new Error('备份文件不是有效的 JSON'); }
  const encrypted = head?.format === ENCRYPTED_FORMAT;
  const data = encrypted ? decryptBackup(raw, passphrase) : validateBackupDocument(raw);
  return {
    encrypted,
    exported: data.exported,
    counts: Object.fromEntries(CATEGORIES.map(k => [k,
      k === 'settings' ? Object.keys(data.settings).length : k === 'startSettings' ? (data.startSettings ? 1 : 0) : (data[k]?.length ?? 0)])),
    data,
  };
}

function mergeBackup(current, data, categories = CATEGORIES) {
  const pick = new Set(Array.isArray(categories) ? categories.filter(k => CATEGORIES.includes(k)) : CATEGORIES);
  const added = {}, skipped = {}, duplicates = {}, capacity = {};
  const next = {};
  const mergeRows = (key, existing, incoming, limit, idOf) => {
    const base = Array.isArray(existing) ? existing.slice() : [];
    const seen = new Set(base.map(idOf));
    let add = 0, duplicate = 0, full = 0;
    const chronological = key === 'history' || key === 'searchQueries';
    const rows = Array.isArray(incoming) ? incoming.slice() : [];
    if (chronological) rows.sort((a,b) => b.time - a.time);
    for (const row of rows) {
      const id = idOf(row);
      if (seen.has(id)) { duplicate++; continue; }
      if (base.length >= limit) { full++; continue; }
      seen.add(id);
      base.push(row);
      add++;
    }
    if (chronological && add) base.sort((a,b) => b.time - a.time);
    next[key] = base;
    added[key] = add; skipped[key] = duplicate + full;
    duplicates[key] = duplicate; capacity[key] = full;
  };
  if (pick.has('bookmarks')) mergeRows('bookmarks', current.bookmarks, data.bookmarks, 2000,
    r => canonicalUrl(r.url));
  if (pick.has('history')) mergeRows('history', current.history, data.history, MAX_HISTORY,
    r => canonicalUrl(r.url));
  if (pick.has('searchQueries')) mergeRows('searchQueries', current.searchQueries, data.searchQueries, MAX_SEARCH_QUERIES,
    r => folds(r.text));
  if (pick.has('credentials')) mergeRows('credentials', current.credentials, data.credentials, MAX_CREDENTIALS,
    r => String(r.id));
  if (pick.has('scripts')) mergeRows('scripts', current.scripts, data.scripts, 50,
    r => String(r.id).toLowerCase());
  const settingsRestored = pick.has('settings') && Object.keys(data.settings || {}).length > 0;
  const startSettingsRestored = pick.has('startSettings') && !!data.startSettings;
  return { next, added, skipped, duplicates, capacity, settingsRestored, startSettingsRestored,
    settings: settingsRestored ? normalizeSettings(data.settings) : {},
    startSettings: startSettingsRestored ? data.startSettings : null };
}

module.exports = {
  BACKUP_FORMAT, ENCRYPTED_FORMAT, MAX_BACKUP_BYTES, MAX_PLAIN_BYTES,
  ITERATIONS, MIN_PASSPHRASE, MAX_PASSPHRASE, CATEGORIES,
  checkPassphrase, buildBackup, exportDocument, encryptBackup, decryptBackup, parseBackup, mergeBackup,
  normalizeSettings, normalizeStartSettings,
};
