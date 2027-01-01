const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const os = require('node:os');
const ts = require('typescript');
const native = require('../desktop/library.cjs');
const source = fs.readFileSync(path.join(__dirname,'../src/library.ts'),'utf8');
const compiled = ts.transpileModule(source, { compilerOptions: { target:ts.ScriptTarget.ES2022, module:ts.ModuleKind.CommonJS } });
const ui = {};
new Function('exports','require',compiled.outputText)(ui, require);
const record = (title,path,time=123) => ({title,url:`https://books.example/${path}`,time});
const notes = { ...record('Lecture Notes','notes',100), folder:'读书' };
const plain = record('Library','index',200);
const active = {id:'a',url:'mica://newtab',title:'Home'};
const opened = {id:'b',...record('Lecture Notes','notes')};
const hidden = {id:'private',isPrivate:true,...record('Secret','secret')};
const snapshot = { activeId:'a', tabs:[active,opened,hidden], bookmarks:[notes,plain], history:[plain,notes, record('China','%E4%B8%AD%E6%96%87')] };

test('local results route to other ordinary tabs, deduplicate URLs and never search across modes', () => {
  const rows = ui.suggestions('ＢＯＯＫＳ',snapshot);
  assert.deepEqual(rows.map(x => x.source), ['tab','bookmark','history']);
  assert.equal(rows[0].tabId, 'b');
  assert.deepEqual(ui.suggestions('secret',snapshot),[]);
  assert.deepEqual(ui.suggestions('books',{...snapshot,activeId:'private'}),[]);
  assert.deepEqual(ui.suggestions('books',{...snapshot,activeId:'missing'}),[]);
  assert.deepEqual(ui.suggestions('  ',snapshot),[]);
  assert.equal(ui.suggestions('中文',snapshot)[0].title,'China');
  assert.equal(ui.suggestions('notes lecture',snapshot).length,1);
  assert.equal(ui.suggestions('读书',snapshot)[0].tabId,'b');
  assert.equal(ui.suggestions('读书',{...snapshot,tabs:[active,hidden]})[0].source,'bookmark');
});
test('address ranking prefers exact hosts and limits long result sets', () => {
  const history = Array.from({length:120},(_,i) => record('stuff','example.org/'+i));
  history.push({...plain,url:'https://example.org/'});
  const rows = ui.suggestions('example.org',{...snapshot,history});
  assert.equal(rows.length,7); assert.equal(rows[0].url,'https://example.org/');
  assert.equal(ui.suggestions('example.org',{...snapshot,history})[1].url,history[0].url);
});
test('filtering retains original indices across folder filters, date and natural title sort', () => {
  const items = [record('A10','x',50),plain,notes,record('A2','y',88)];
  const indices = (...args) => ui.filterRecords(items,...args).map(r=>r.index);
  assert.deepEqual(indices('',null,'title'),[3,0,2,1]);
  assert.deepEqual(indices('books',null,'recent'),[1,2,3,0]);
  assert.deepEqual(indices('读书 notes','读书','recent'),[2]);
  assert.deepEqual(indices('','', 'oldest'),[0,3,1]);
  assert.deepEqual(items.map(b=>b.title),['A10','Library','Lecture Notes','A2']);
});
test('calendar groups use local dates across year and month boundaries', () => {
  const now = new Date(2026,0,1,0,5);
  assert.equal(ui.dayLabel(+now,now),'今天');
  assert.equal(ui.dayLabel(+new Date(2025,11,31,0,1),now),'昨天');
  assert.equal(ui.dayLabel(+new Date(2025,11,30,23,59),now),'2025 年 12 月 30 日');
  assert.equal(ui.dayLabel(0,now),'日期未知');
});
test('import preview treats documents as data and skips disallowed or repeated addresses', () => {
  const invalid = ['file:///a','data:text/plain,abc','http://a@b.example/', 'https://appassets.androidplatform.net/','https://a.example/\\b', 'javascript:void(0)'];
  const bookmarks = [notes,plain,{...plain,url:'https://BOOKS.example:443/index'},...invalid.map(url=>({...plain,url})),null];
  const preview = ui.previewImport('\uFEFF'+JSON.stringify({format:'mica-bookmarks-v1',bookmarks}),[plain]);
  assert.deepEqual(preview,{records:[notes],duplicate:2,invalid:7});
  for (const url of invalid) assert.throws(() => native.merge([],[notes,{...plain,url}]));
  for (const text of ['null','[]','{','<html>','{"bookmarks":[]}']) assert.throws(() => ui.previewImport(text,[]));
  assert.throws(() => ui.previewImport(JSON.stringify({format:'mica-bookmarks-v1',bookmarks:Array(2001).fill(plain)}),[]));
});
test('native backup and renderer import preserve only bookmark fields, never overwrite existing URLs', () => {
  const bytes = native.backup([{...notes,other:'not exported'},plain]);
  const preview = ui.previewImport(bytes.toString(),[]);
  assert.deepEqual(native.merge([],preview.records),[notes,plain]);
  assert.equal(bytes.includes('not exported'),false);
  assert.throws(()=>native.merge([plain],[notes,plain]));
  assert.throws(()=>native.merge([plain],[{...notes,time:0}]));
  assert.throws(()=>native.merge([plain],[{...notes,folder:'x'.repeat(41)}]));
  assert.throws(()=>native.merge(Array(2000).fill(plain),[notes]));
  assert.throws(()=>native.backup(Array(500).fill(record('X','x'.repeat(5000)))));
});
test('native edits keep URL and time, and reject malformed history selections', () => {
  const items = [plain,notes];
  const edited = native.edit(items,{...notes,time:999,folder:'',title:'  Reading  '});
  assert.deepEqual(edited[1],record('Reading','notes',100));
  assert.equal(items[1].folder,'读书');
  assert.throws(()=>native.edit(items,{...notes,title:'\t'}));
  for (const selection of [null,[],[0,0],[-1],[1.1],['1'],[2]]) assert.throws(()=>native.removeRows(items,selection));
  assert.deepEqual(native.removeRows(items,[1]),[plain]);
  assert.deepEqual(native.removeRows(items,[1,0]),[]);
  assert.throws(()=>native.checkRevision(4,5));
});
test('file dialog round trip is bounded, cancellable, rejects stale exports and existing files',async t=>{
  const dir=fs.mkdtempSync(path.join(os.tmpdir(),'mica-library-'));
  t.after(()=>fs.rmSync(dir,{recursive:true,force:true}));
  const filePath=path.join(dir,'fixture.json');
  const dialog={showSaveDialog:async()=>({filePath}),showOpenDialog:async()=>({filePaths:[filePath]})};
  await assert.rejects(native.save(dialog,null,[notes],()=>false));
  assert.ok(!fs.existsSync(filePath));
  assert.equal(await native.save(dialog,null,[notes],()=>true),1);
  await assert.rejects(native.save(dialog,null,[plain],()=>true),/已存在/);
  assert.deepEqual(ui.previewImport(await native.pick(dialog,null),[]).records,[notes]);
  fs.writeFileSync(filePath,Buffer.alloc(2*1024*1024+1));
  await assert.rejects(native.pick(dialog,null),/2 MiB/);
  const cancel = async()=>({canceled:true});
  assert.equal(await native.pick({showOpenDialog:cancel},null),null);
  assert.equal(await native.save({showSaveDialog:cancel},null,[notes],()=>true),null);
});
test('HTML bookmark preview parses Chrome/Edge exports, deduplicates and merges folders', () => {
  const html = `<DL><p><DT><H3>书签栏</H3><DL><p><DT><A HREF="https://books.example/new?x=1&amp;y=2" ADD_DATE="1700000000">New &amp; Book</A><DT><H3>技术</H3><DL><p><DT><A HREF="https://books.example/notes">Duplicate</A><DT><A HREF="https://docs.example/guide">Guide</A></DL><p></DL><p></DL><p>`;
  const preview = ui.previewImport(html, [notes]);
  assert.equal(preview.duplicate, 1);
  assert.equal(preview.invalid, 0);
  assert.equal(preview.records.length, 2);
  assert.deepEqual(preview.records[0], { title: 'New & Book', url: 'https://books.example/new?x=1&y=2', time: 1700000000000 });
  assert.equal(preview.records[1].title, 'Guide');
  assert.equal(preview.records[1].url, 'https://docs.example/guide');
  assert.equal(preview.records[1].folder, '技术');
  assert.ok(preview.records[1].time > 0);
  assert.throws(() => ui.previewImport('<html>not bookmarks</html>', []), /书签 HTML/);
});

test('revision-keyed index is reused for the same array and rebuilt when data or revision changes', () => {
  const state = { ...snapshot, bookmarkRevision: 7, historyRevision: 3 };
  assert.equal(ui.suggestions('lecture', state)[0].title, 'Lecture Notes');
  // 同一修订号 + 同一数组引用：命中缓存且结果不变。
  assert.deepEqual(ui.suggestions('lecture', state), ui.suggestions('lecture', state));
  // 修订号不变但数组已换成新内容：不得返回旧索引。
  const replaced = { ...state, bookmarks: [{ ...record('Lecture Slides', 'slides'), folder: '读书' }] };
  const replacedRows = ui.suggestions('lecture', replaced);
  assert.ok(replacedRows.some(row => row.source === 'bookmark' && row.title === 'Lecture Slides'));
  assert.ok(!replacedRows.some(row => row.source === 'bookmark' && row.url.includes('/notes')));
  // 修订号推进（新数组）：新资料立即可检索。
  const grown = { ...state, bookmarks: [...state.bookmarks, { ...record('Lecture Video', 'video'), folder: '读书' }], bookmarkRevision: 8 };
  assert.ok(ui.suggestions('lecture', grown).some(row => row.title === 'Lecture Video'));
});

test('bookmark validation keeps stable invalid, stale and capacity codes without changing existing rows', async t => {
  const stale = fn => assert.throws(fn, error => error.code === 'STALE_DOCUMENT');
  const invalid = fn => assert.throws(fn, error => error.code === 'INVALID_INPUT');
  stale(() => native.edit([plain], { ...notes }));
  stale(() => native.removeByUrls([plain], [notes.url]));
  stale(() => native.merge([plain], [plain]));
  invalid(() => native.removeByUrls([plain], [plain.url, plain.url]));
  invalid(() => native.moveByUrls([plain], [plain.url], 'x'.repeat(41)));
  assert.throws(() => native.merge(Array(2000).fill(plain), [notes]), e => e.code === 'CAPACITY_EXCEEDED');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'mica-bookmark-errors-')); t.after(() => fs.rmSync(dir, { recursive: true, force: true }));
  const file = path.join(dir, 'file.json'), dialog = { showOpenDialog: async () => ({ filePaths: [file] }) };
  fs.writeFileSync(file, Buffer.from([0xc3,0x28]));
  await assert.rejects(native.pick(dialog), e => e.code === 'INVALID_INPUT');
  fs.writeFileSync(file, Buffer.alloc(2*1024*1024+1));
  await assert.rejects(native.pick(dialog), e => e.code === 'CAPACITY_EXCEEDED');
  assert.deepEqual(native.moveByUrls([plain, notes], [plain.url], 'Work'), [{ ...plain, folder: 'Work' }, notes]);
  assert.equal(plain.folder, undefined);
});
