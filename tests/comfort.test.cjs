const test = require('node:test');
const assert = require('node:assert/strict');
const { dimensions, pickWallpaper, readArticle, translationUrl, requestIcon } = require('../desktop/comfort.cjs');
const png = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=';

test('translation binds the previewed HTTPS path and never includes a private query or fragment', () => {
  const source = 'https://www.example.org/news/a%20b';
  for (const target of ['zh-CN','zh-TW','en','ja']) {
    const dest = new URL(translationUrl(source+'?session=demo#draft',{source,target}));
    assert.equal(dest.origin+dest.pathname,'https://translate.google.com/translate');
    assert.deepEqual(Object.fromEntries(dest.searchParams),{sl:'auto',tl:target,u:source});
  }
  for (const url of ['http://www.example.org/','https://example.lan/','https://example.local./','https://foo.internal/',
    'https://localhost/','https://www.localhost/','https://a.intranet/','https://foo.onion/','https://printer/',
    'https://127.1/','https://[::1]/','https://0x7f000001/','https://192.168.1.2/', 'https://foo.appassets.androidplatform.net/',
    'https://x@www.example.org/','https://www.example.org./','https://www.example.org../',source+'b'.repeat(1600)]) {
    assert.throws(()=>translationUrl(url,{source:url,target:'en'}),url);
  }
  for (const bad of [{source:source+'/x', target:'en'}, {source,target:'other'}, {source}, {target:'en'}])
    assert.throws(()=>translationUrl(source,bad));
});

test('wallpaper preflight checks dimensions, image type and header bounds before decode', async () => {
  const p = Buffer.from(png,'base64');
  assert.equal(dimensions(p),true);
  p.writeUInt32BE(16385,16); assert.equal(dimensions(p),false);
  p.writeUInt32BE(7000,16); p.writeUInt32BE(7000,20); assert.equal(dimensions(p),false);
  const jpeg = Buffer.from('ffd8ffe0000600000000ffc0000b080020004001011100ffd9','hex');
  assert.equal(dimensions(jpeg),true);
  for (const invalid of [Buffer.alloc(40,255),Buffer.from('not a picture'),jpeg.subarray(0,14), Buffer.from('<svg onload="alert(1)"></svg>')]) assert.equal(dimensions(invalid),false);
  assert.equal(await pickWallpaper({showOpenDialog:async()=>({canceled:true})},null,null,()=>true),null);
  assert.equal(await pickWallpaper({showOpenDialog:async()=>({filePaths:['not-read']})},null,null,()=>false),null);
});

test('article reply only crosses as bounded text and is rejected after a document switch', async () => {
  const good = { title:'Title', paragraphs:['<i>plain text</i>'], truncated:false };
  const read = (value,current=true)=>readArticle({executeJavaScriptInIsolatedWorld:async (world,[{code}])=>{
    assert.equal(world,612); assert.ok(code.includes('document.body')); return value;
  }},()=>current);
  assert.deepEqual(await read({...good,other:'ignored'}),good);
  for (const row of [null,'fake',{...good,title:1},{...good,paragraphs:['x'.repeat(100001)]},{...good,paragraphs:[null]},
    {...good,paragraphs:Array(801).fill('x')},{...good,truncated:'true'}]) assert.equal(await read(row),null);
  await assert.rejects(read(good,false),/网页已变化/);
});

test('favicon reports one validated PNG to chrome and ignores private, navigated and detached tabs', async () => {
  const url='https://news.example.org/article';
  const events=[];
  const icon='data:image/png;base64,'+png;
  const wc={getURL:()=>url,isDestroyed:()=>false,executeJavaScriptInIsolatedWorld:async()=>icon};
  const tab={id:'1',view:{webContents:wc},documentRevision:1,url};
  const run = () => requestIcon(tab,wc,data=>events.push(data));
  await run();
  assert.deepEqual(events,[{type:'siteIcon',tabId:'1',documentRevision:1,url,icon}]);
  tab.isPrivate=true; await run(); tab.isPrivate=false;
  const pending=run(); tab.documentRevision++; await pending;
  for (const value of ['https://unrelated.example/favicon.png','data:image/svg+xml;base64,abc',icon+'A'.repeat(12000),null]) {
    wc.executeJavaScriptInIsolatedWorld=async()=>value; await run();
  }
  wc.executeJavaScriptInIsolatedWorld=async()=>icon; tab.view=null; await run();
  assert.equal(events.length,1);
});
