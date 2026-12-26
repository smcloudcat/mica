import type { Bookmark, SearchQuery, Snapshot } from './types';
import { parseBookmarkHtml } from '../shared/bookmark-html.mjs';
import { parseChromeBookmarks } from '../shared/chrome-bookmarks.mjs';

export const MAX_BOOKMARKS = 2000;
export const PAGE_SIZE = 60;
const controls = /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;
export function label(value: string, length: number) {
  return value.replace(controls, ' ').trim().slice(0, length).replace(/[\ud800-\udbff]$/, '');
}

export function webAddress(input: unknown) {
  if (typeof input !== 'string' || input.length > 8192 || !/^https?:\/\/[^/\\\s]/i.test(input) || /[\s\\\u0000-\u001f\u007f-\u009f]/.test(input)) return null;
  try {
    const u = new URL(input);
    const host = u.hostname.toLowerCase().replace(/\.+$/, '');
    if (!host || /^https?:\/\/[^/?#]*@/i.test(input) || u.href.length > 8192 || /(^|\.)appassets\.androidplatform\.net$/.test(host)) return null;
    return u;
  } catch { return null; }
}

const fold = (value: string) => value.normalize('NFKC').toLowerCase();
const terms = (query: string) => fold(query).trim().split(/\s+/).filter(Boolean);
// 同一份快照内条目的文本与网址派生值不变：按条目对象缓存，避免每次按键重复 NFKC、解码与 URL 解析。
type Indexed = { text: string; href: string; host: string; titleFold: string; titleLabel: string };
const indexedCache = new WeakMap<object, Indexed>();
function indexed(item: Pick<Bookmark, 'title' | 'url' | 'folder'>): Indexed {
  const cached = indexedCache.get(item);
  if (cached) return cached;
  let address = item.url;
  if (address.includes('%')) {
    try { address += ' ' + decodeURIComponent(address); } catch { /* Keep the literal URL searchable. */ }
  }
  const text = fold(`${item.title} ${address} ${item.folder ?? ''}`);
  const u = webAddress(item.url);
  const entry: Indexed = u
    ? { text, href: u.href, host: u.hostname.replace(/^www\./, ''), titleFold: fold(item.title), titleLabel: label(item.title, 160) }
    : { text, href: '', host: '', titleFold: '', titleLabel: '' };
  indexedCache.set(item, entry);
  return entry;
}
function searchable(item: Pick<Bookmark, 'title' | 'url' | 'folder'>) {
  return indexed(item).text;
}

export type Suggestion = { url: string; title: string; source: 'tab' | 'bookmark' | 'history' | 'query'; tabId?: string; query?: string; time?: number };
type Indexable = Pick<Bookmark, 'title' | 'url' | 'folder'>;
type IndexedRow = { item: Indexable; entry: Indexed };
export type SuggestionState = Pick<Snapshot, 'activeId' | 'tabs' | 'bookmarks' | 'history'>
  & { searchQueries?: SearchQuery[]; bookmarkRevision?: number; historyRevision?: number };
// 收藏与历史的派生检索索引按修订号复用：资料未变时，按键只遍历现成的索引行，
// 不再每次重新建立行对象；修订号推进或调用方给出新数组时才重建。
const revisionIndexes = new Map<string, { rows: readonly Indexable[]; entries: IndexedRow[] }>();
const arrayIndexes = new WeakMap<readonly Indexable[], IndexedRow[]>();
const REVISION_INDEX_LIMIT = 8;
function buildIndex(rows: readonly Indexable[]): IndexedRow[] {
  return rows.map(item => ({ item, entry: indexed(item) }));
}
function rowsIndex(kind: 'bookmarks' | 'history', rows: readonly Indexable[], revision: number | undefined): IndexedRow[] {
  if (typeof revision === 'number' && Number.isSafeInteger(revision) && revision >= 0) {
    const key = `${kind}:${revision}`;
    const hit = revisionIndexes.get(key);
    if (hit && hit.rows === rows) return hit.entries;
    const entries = buildIndex(rows);
    revisionIndexes.delete(key);
    revisionIndexes.set(key, { rows, entries });
    if (revisionIndexes.size > REVISION_INDEX_LIMIT) {
      const oldest = revisionIndexes.keys().next().value;
      if (oldest !== undefined) revisionIndexes.delete(oldest);
    }
    return entries;
  }
  let entries = arrayIndexes.get(rows);
  if (!entries) { entries = buildIndex(rows); arrayIndexes.set(rows, entries); }
  return entries;
}
const addressLike = (value: string) =>
  /^[a-z][a-z\d+.-]*:/i.test(value) ||
  /^(localhost|\[[\da-f:]+\]|[^\s/]+\.[^\s/]+)(:\d+)?([/?#]|$)/i.test(value);

export function suggestions(input: string, state: SuggestionState): Suggestion[] {
  const active = state.tabs.find(t => t.id === state.activeId);
  const raw = input.trim();
  const query = fold(raw);
  if (!active || active.isPrivate || query.length > 256) return [];
  if (!query) return (state.searchQueries ?? []).slice(0, 5)
    .map(row => ({ url: '', title: label(row.text, 160), source: 'query' as const, query: row.text, time: row.time }));
  const words = terms(query);
  // A bookmark's custom name or folder can match even when its open tab's
  // page title does not. Still route to that tab instead of loading a copy.
  const ordinary = state.tabs.filter(t => !t.isPrivate && t.id !== active.id);
  const opened = new Map<string, typeof ordinary[number]>();
  for (const tab of ordinary) {
    const entry = indexed(tab);
    if (entry.href && !opened.has(entry.href)) opened.set(entry.href, tab);
  }
  const bookmarkRows = rowsIndex('bookmarks', state.bookmarks, state.bookmarkRevision);
  const historyRows = rowsIndex('history', state.history, state.historyRevision);
  // 高命中查询会命中全部几千行；只维护按“排名降序、同分先到先得”排序的前 7 条，
  // 不再为每次按键建立整张匹配表并排序全部结果。
  const best: { rank: number; row: Suggestion }[] = [];
  const seenHref = new Set<string>();
  const matches = (text: string) => {
    for (let i = 0; i < words.length; i++) if (!text.includes(words[i])) return false;
    return true;
  };
  function add(item: Indexable, entry: Indexed, source: Suggestion['source'], tabId?: string) {
    if (typeof item.url !== 'string' || typeof item.title !== 'string') return;
    if (!matches(entry.text)) return;
    const href = entry.href;
    if (!href || seenHref.has(href)) return;
    seenHref.add(href);
    const target = source === 'tab' ? undefined : opened.get(href);
    const kind = target ? 'tab' : source;
    const host = entry.host;
    const title = entry.titleFold;
    const rank = (host === query || href.toLowerCase() === query ? 100 :
      host.startsWith(query) || title.startsWith(query) ? 60 : title.includes(query) ? 40 : 20)
      + (kind === 'tab' ? 15 : kind === 'bookmark' ? 8 : 0);
    // 插到所有严格更高分条目之后、同分条目之后，保持与稳定排序一致的先到先得顺序。
    if (best.length === 7 && rank <= best[6].rank) return;
    let at = best.length;
    while (at > 0 && best[at - 1].rank < rank) at--;
    best.splice(at, 0, { rank, row: { source: kind, tabId: target?.id ?? tabId, url: target?.url ?? item.url, title: entry.titleLabel || host } });
    if (best.length > 7) best.pop();
  }
  for (const t of ordinary) add(t, indexed(t), 'tab', t.id);
  for (const row of bookmarkRows) add(row.item, row.entry, 'bookmark');
  for (const row of historyRows) add(row.item, row.entry, 'history');
  const urlRows = best.map(m => m.row);
  if (addressLike(raw)) return urlRows;
  const queryRows: { rank: number; row: Suggestion }[] = [];
  const seen = new Set<string>();
  for (const row of state.searchQueries ?? []) {
    const text = fold(row.text);
    if (!matches(text) || seen.has(text)) continue;
    seen.add(text);
    const rank = text === query ? 240 : text.startsWith(query) ? 190 : 130;
    queryRows.push({ rank, row: { url: '', title: label(row.text, 160), source: 'query', query: row.text, time: row.time } });
  }
  queryRows.sort((a,b) => b.rank - a.rank || (b.row.time ?? 0) - (a.row.time ?? 0));
  return [...queryRows.slice(0, 3).map(m => m.row), ...urlRows].slice(0, 8);
}

export function completionFor(input: string, items: Suggestion[]): string | null {
  const raw = input.trim();
  const first = items[0];
  if (!raw || !first || first.source !== 'query' || !first.query) return null;
  const prefix = fold(raw);
  const text = fold(first.query);
  return text.startsWith(prefix) && text !== prefix ? first.query : null;
}

export type Order = 'recent' | 'oldest' | 'title';
export type Range = 'all' | 'today' | 'week' | 'month';
// 本地自然日零点与下次刷新延时：定时器在下一零点 +100ms 触发，平时最多每小时兜底唤醒一次，
// 兼顾系统睡眠唤醒或时钟调整；回前台（focus/visibilitychange/pageshow）另有即时校正。
export function localDayStart(time: number | Date): number {
  const d = time instanceof Date ? time : new Date(time);
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}
export function nextDayRefreshDelay(now = new Date(), maxDelayMs = 3_600_000): number {
  const nextMidnight = new Date(now.getFullYear(), now.getMonth(), now.getDate() + 1).getTime();
  return Math.max(200, Math.min(maxDelayMs, nextMidnight - now.getTime() + 100));
}
export function rangeStart(range: Range, now = new Date()) {
  const day = new Date(now.getFullYear(), now.getMonth(), now.getDate()).getTime();
  if (range === 'today') return day;
  if (range === 'week') return day - 6 * 86400000;
  if (range === 'month') return day - 29 * 86400000;
  return 0;
}
export function filterRecords(items: Bookmark[], query: string, folder: string | null, order: Order, range: Range = 'all', now = new Date()) {
  const words = terms(query);
  const start = rangeStart(range, now);
  const rows = items.map((item,index) => ({ item, index })).filter(({item}) => {
    if (folder !== null && (item.folder ?? '') !== folder) return false;
    if (range !== 'all' && !(item.time >= start)) return false;
    if (!words.length) return true;
    const text = searchable(item);
    return words.every(word => text.includes(word));
  });
  if (order === 'title') {
    const compare = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'base' }).compare;
    rows.sort((a,b) => compare(a.item.title,b.item.title));
  } else rows.sort((a,b) => (order === 'oldest' ? 1 : -1) * (a.item.time - b.item.time));
  return rows;
}
export function filterSearchQueries(items: SearchQuery[], query: string, order: Order, range: Range = 'all', now = new Date()) {
  const words = terms(query);
  const start = rangeStart(range, now);
  const rows = items.map((item, index) => ({ item, index })).filter(({item}) => {
    if (range !== 'all' && !(item.time >= start)) return false;
    return words.every(word => fold(item.text).includes(word));
  });
  if (order === 'title') {
    const compare = new Intl.Collator('zh-CN', { numeric: true, sensitivity: 'base' }).compare;
    rows.sort((a,b) => compare(a.item.text,b.item.text));
  } else rows.sort((a,b) => (order === 'oldest' ? 1 : -1) * (a.item.time - b.item.time));
  return rows;
}

export function dayLabel(time: number, now = new Date()) {
  const d = new Date(time);
  if (!(time > 0) || !Number.isFinite(d.getTime())) return '日期未知';
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  if (d.toDateString() === now.toDateString()) return '今天';
  if (d.toDateString() === yesterday.toDateString()) return '昨天';
  return `${d.getFullYear()} 年 ${d.getMonth()+1} 月 ${d.getDate()} 日`;
}

// 0.8.0 历史列表只分三段：今天 / 昨天 / 更早（更早的具体日期不再占一行标题）。
export function historyGroup(time: number, now = new Date()) {
  const d = new Date(time);
  if (!(time > 0) || !Number.isFinite(d.getTime())) return '日期未知';
  if (d.toDateString() === now.toDateString()) return '今天';
  const yesterday = new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1);
  if (d.toDateString() === yesterday.toDateString()) return '昨天';
  return '更早';
}

// Both native pickers supply a bounded UTF-8 document. No HTML is ever rendered,
// no URLs are fetched, and native storage validates the projected records again.
export function previewImport(raw: string, existing: Bookmark[]) {
  const source = raw.replace(/^\uFEFF/, '');
  const trimmed = source.trimStart();
  let rows: any[];
  if (trimmed.startsWith('{') || trimmed.startsWith('[')) {
    let data;
    try { data = JSON.parse(source); } catch { throw new Error('文件不是有效的 JSON。'); }
    if (data?.format === 'mica-bookmarks-v1' && Array.isArray(data.bookmarks)) rows = data.bookmarks;
    else if (data?.version === 1 && data?.roots && typeof data.roots === 'object') rows = parseChromeBookmarks(source).records;
    else throw new Error('请选择 Mica 收藏 JSON、Chrome／Edge Bookmarks 或书签 HTML 文件。');
  } else if (/<DL\b|<A\b[^>]*\bhref\s*=/i.test(source)) {
    rows = parseBookmarkHtml(source);
  } else {
    throw new Error('请选择 Mica 收藏 JSON、Chrome／Edge Bookmarks 或书签 HTML 文件。');
  }
  if (rows.length > MAX_BOOKMARKS) throw new Error('文件超过 2,000 条，请拆分后再导入。');
  const seen = new Set(existing.map(b => webAddress(b.url)?.href));
  let invalid = 0, duplicate = 0;
  const records: Bookmark[] = [];
  for (const row of rows) {
    const u = webAddress(row?.url);
    if (!u || typeof row.title !== 'string' || (row.folder !== undefined && typeof row.folder !== 'string')) { invalid++; continue; }
    if (seen.has(u.href)) { duplicate++; continue; }
    seen.add(u.href);
    const folder = label(row.folder ?? '', 40);
    const time = Number.isSafeInteger(row.time) && row.time > 0 && row.time <= 8640000000000000 ? row.time : Date.now();
    records.push({ title: label(row.title, 160) || label(u.hostname,160), url: u.href, time, ...(folder ? { folder } : {}) });
  }
  if (existing.length + records.length > MAX_BOOKMARKS) throw new Error('合并后将超过 2,000 条，未导入任何收藏。');
  if (JSON.stringify(records).length > 2500000) throw new Error('规范化后的内容过大，请拆分后导入。');
  return { records, duplicate, invalid };
}
