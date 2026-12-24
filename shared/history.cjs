const { isAddressInput, enginePrefix } = require('./core.cjs');

const MAX_HISTORY = 5000;
const MAX_SEARCH_QUERIES = 500;
const MAX_QUERY_LENGTH = 256;
const MAX_VISITS = 100000;
const MAX_TIME = 8640000000000000;
const controls = /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;
const fold = (value) => value.normalize('NFKC').toLowerCase();

function cleanQuery(input) {
  if (typeof input !== 'string' || isAddressInput(input)) return '';
  const prefixed = enginePrefix(input);
  const value = (prefixed ? prefixed.query : input).replace(controls, ' ').replace(/\s+/g, ' ').trim();
  return value.length > 0 && value.length <= MAX_QUERY_LENGTH ? value : '';
}

function validTime(value) {
  return Number.isSafeInteger(value) && value > 0 && value <= MAX_TIME;
}

// Search queries typed by the user, newest first. Never contains URLs or
// private-mode input. Old rows without a time are ignored on restore.
function normalizeQueries(items) {
  if (!Array.isArray(items)) return [];
  const seen = new Map();
  for (const row of items) {
    if (!row || typeof row !== 'object') continue;
    const text = cleanQuery(row.text);
    const time = row.time;
    if (!text || !validTime(time)) continue;
    const key = fold(text);
    const previous = seen.get(key);
    if (!previous || previous.time < time) seen.set(key, { text, time });
  }
  return [...seen.values()].sort((a, b) => b.time - a.time).slice(0, MAX_SEARCH_QUERIES);
}

function recordQuery(items, input, time = Date.now()) {
  const text = cleanQuery(input);
  if (!text || !validTime(time)) return null;
  const rows = normalizeQueries(items);
  const key = fold(text);
  const pos = rows.findIndex(row => fold(row.text) === key);
  if (pos >= 0 && rows[pos].text === text && rows[pos].time === time) return { rows, changed: false };
  if (pos >= 0) rows.splice(pos, 1);
  rows.unshift({ text, time });
  return { rows: rows.slice(0, MAX_SEARCH_QUERIES), changed: true };
}

function removeQuery(items, index) {
  if (!Array.isArray(items) || !Number.isInteger(index) || index < 0 || index >= items.length)
    throw new Error('请重新选择搜索记录');
  return items.filter((_, i) => i !== index);
}

// History keeps one row per visited URL, with a visit counter for repeat visits.
function normalizeVisits(items) {
  if (!Array.isArray(items)) return [];
  const seen = new Set();
  const rows = [];
  for (const row of items) {
    if (!row || typeof row !== 'object' || typeof row.url !== 'string' || seen.has(row.url)) continue;
    const visits = Number.isSafeInteger(row.visits) ? Math.max(1, Math.min(MAX_VISITS, row.visits)) : 1;
    seen.add(row.url);
    rows.push({
      url: row.url,
      title: typeof row.title === 'string' ? row.title : '',
      time: Number.isFinite(row.time) ? row.time : 0,
      visits,
    });
  }
  return rows;
}

function recordVisit(items, { url, title, time }) {
  const rows = normalizeVisits(items);
  const pos = rows.findIndex(row => row.url === url);
  const visits = pos >= 0 ? Math.min(MAX_VISITS, rows[pos].visits + 1) : 1;
  if (pos >= 0) rows.splice(pos, 1);
  const visit = { url, title, time, visits };
  rows.unshift(visit);
  return { rows: rows.slice(0, MAX_HISTORY), visit };
}

module.exports = {
  MAX_HISTORY,
  MAX_SEARCH_QUERIES,
  cleanQuery,
  normalizeQueries,
  recordQuery,
  removeQuery,
  normalizeVisits,
  recordVisit,
};
