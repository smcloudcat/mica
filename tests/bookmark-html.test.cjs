const test = require('node:test');
const assert = require('node:assert/strict');
const { parseBookmarkHtml } = require('../shared/bookmark-html.mjs');

const SAMPLE = `<!DOCTYPE NETSCAPE-Bookmark-file-1>
<META HTTP-EQUIV="Content-Type" CONTENT="text/html; charset=UTF-8">
<TITLE>Bookmarks</TITLE>
<H1>Bookmarks</H1>
<DL><p>
  <DT><H3 ADD_DATE="1">书签栏</H3>
  <DL><p>
    <DT><A HREF="https://example.com/a?x=1&amp;y=2" ADD_DATE="1700000000">Example &amp; Co</A>
    <DT><H3>技术 &amp; 阅读</H3>
    <DL><p>
      <DT><A HREF="https://docs.example.org/guide">Docs &lt;Guide&gt;</A>
    </DL><p>
    <DT><H3>其他书签</H3>
    <DL><p><DT><A HREF="https://other.example/">Other</A></DL><p>
  </DL><p>
</DL><p>`;

test('parseBookmarkHtml extracts urls, titles, folders, entities and dates', () => {
  const rows = parseBookmarkHtml(SAMPLE);
  assert.equal(rows.length, 3);
  assert.deepEqual(rows[0], {
    url: 'https://example.com/a?x=1&y=2',
    title: 'Example & Co',
    folder: '',
    time: 1700000000000,
  });
  assert.deepEqual(rows[1], {
    url: 'https://docs.example.org/guide',
    title: 'Docs <Guide>',
    folder: '技术 & 阅读',
  });
  assert.deepEqual(rows[2], { url: 'https://other.example/', title: 'Other', folder: '' });
});

test('parseBookmarkHtml rejects non-bookmark input and bounds oversized files', () => {
  assert.throws(() => parseBookmarkHtml('<html><body>not bookmarks</body></html>'), /书签 HTML/);
  assert.throws(() => parseBookmarkHtml('<DL>' + '<A HREF="https://a.example/">x</A>'.repeat(5001) + '</DL>'), /5,000/);
  assert.throws(() => parseBookmarkHtml(null), /不是文本/);
  assert.deepEqual(parseBookmarkHtml('<DL><p></DL>'), []);
});
