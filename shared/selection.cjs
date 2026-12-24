const { searchUrl } = require('./core.cjs');

const MAX_SELECTION = 200;
const CONTROL = /[\u0000-\u001f\u007f-\u009f\u202a-\u202e\u2066-\u2069]/g;

function selectionQuery(raw) {
  if (typeof raw !== 'string') return '';
  return raw.replace(CONTROL, ' ').replace(/\s+/g, ' ').trim().slice(0, MAX_SELECTION).trim();
}

function selectionSearchUrl(raw, engine, template) {
  const query = selectionQuery(raw);
  if (!query) return '';
  return searchUrl(query, engine, template);
}

module.exports = { MAX_SELECTION, selectionQuery, selectionSearchUrl };
