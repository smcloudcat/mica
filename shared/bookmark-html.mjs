const ROOT_NAMES = new Set([
  '书签栏', 'bookmarks bar', 'bookmarks toolbar', '其他书签', 'other bookmarks',
  '收藏夹栏', 'favorites bar', '收藏夹', 'favorites', 'bookmarks', '书签',
]);
const NAMED = { amp: '&', lt: '<', gt: '>', quot: '"', apos: "'", nbsp: ' ' };

function decodeEntities(value) {
  return String(value ?? '').replace(/&(#x[0-9a-f]+|#[0-9]+|[a-z]+);/gi, (match, entity) => {
    if (entity[0] === '#') {
      const code = entity[1].toLowerCase() === 'x' ? parseInt(entity.slice(2), 16) : parseInt(entity.slice(1), 10);
      if (!Number.isFinite(code) || code <= 0 || code > 0x10ffff || (code >= 0xd800 && code <= 0xdfff)) return match;
      try { return String.fromCodePoint(code); } catch { return match; }
    }
    return Object.hasOwn(NAMED, entity.toLowerCase()) ? NAMED[entity.toLowerCase()] : match;
  });
}

function text(value) {
  return decodeEntities(String(value ?? '').replace(/<[^>]*>/g, ' ')).replace(/\s+/g, ' ').trim();
}

// Parse Netscape bookmark HTML exported by Chrome, Edge and similar browsers.
// No HTML is rendered or fetched; only URL/title/folder/ADD_DATE metadata is read.
export function parseBookmarkHtml(raw) {
  if (typeof raw !== 'string') throw new Error('书签文件不是文本');
  const source = raw.replace(/^\uFEFF/, '');
  if (source.length > 2 * 1024 * 1024 + 1) throw new Error('书签文件超过 2 MiB');
  const rows = [];
  const stack = [];
  let pendingFolder = null;
  const pattern = /<DL\b[^>]*>|<\/DL\s*>|<H3\b[^>]*>([\s\S]*?)<\/H3\s*>|<A\b[^>]*?\bhref\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s>]+))[^>]*>([\s\S]*?)<\/A\s*>/gi;
  let match;
  while ((match = pattern.exec(source))) {
    const token = match[0];
    if (/^<DL\b/i.test(token)) {
      stack.push(pendingFolder ?? '');
      pendingFolder = null;
      continue;
    }
    if (/^<\/DL/i.test(token)) {
      if (stack.length) stack.pop();
      continue;
    }
    if (/^<H3\b/i.test(token)) {
      pendingFolder = text(match[1]);
      continue;
    }
    const url = decodeEntities(match[2] ?? match[3] ?? match[4] ?? '').trim();
    const title = text(match[5] ?? '');
    const folder = [...stack].reverse().find((name) => name && !ROOT_NAMES.has(name.toLowerCase())) || '';
    const addMatch = /(?:^|\s)add_date\s*=\s*"([^"]*)"/i.exec(token);
    const seconds = addMatch ? Number(addMatch[1]) : NaN;
    const time = Number.isFinite(seconds) && seconds > 0 && seconds <= 8640000000 ? Math.round(seconds * 1000) : undefined;
    rows.push({ url, title, folder, ...(time ? { time } : {}) });
    if (rows.length > 5000) throw new Error('书签文件超过 5,000 条，请拆分后再导入');
  }
  if (!rows.length && !/<DL\b/i.test(source)) throw new Error('文件不是 Chrome／Edge 导出的书签 HTML');
  return rows;
}
