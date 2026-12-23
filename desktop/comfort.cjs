const fs = require('node:fs');
const path = require('node:path');
const { isIP } = require('node:net');
const reader = fs.readFileSync(path.join(__dirname, '../shared/reader.js'), 'utf8');
const iconScript = fs.readFileSync(path.join(__dirname, 'icon.js'), 'utf8');
const imageLimit = 12 * 1024 * 1024;

// A web page never receives an IPC bridge. Even results from an isolated world
// are untrusted, non-executable data, bound to the requesting document twice.
async function readArticle(wc, isCurrent) {
  let result;
  try { result = await wc.executeJavaScriptInIsolatedWorld(612, [{ code: reader }]); }
  catch { throw new Error('暂时无法读取这篇文章，请重试'); }
  if (!isCurrent()) throw new Error('网页已变化，请重新打开阅读模式');
  if (result == null) return null;
  const {title, paragraphs, truncated} = result;
  if (typeof title !== 'string' || title.length > 240 || typeof truncated !== 'boolean' ||
      !Array.isArray(paragraphs) || paragraphs.length > 800 ||
      paragraphs.some(s => typeof s !== 'string') || paragraphs.reduce((n,s) => n + s.length, 0) > 100000) return null;
  return {title, paragraphs, truncated};
}

async function requestIcon(tab, wc, send) {
  const { id, url, documentRevision } = tab;
  if (tab.isPrivate || tab.error || !documentRevision || !/^https?:\/\//.test(url)) return;
  try {
    if (wc.isDestroyed() || wc.getURL() !== url) return;
    const icon = await wc.executeJavaScriptInIsolatedWorld(613, [{code: iconScript}]);
    if (tab.view?.webContents !== wc || wc.isDestroyed() || tab.documentRevision !== documentRevision ||
        tab.url !== url || wc.getURL() !== url || tab.error || tab.isPrivate) return;
    if (typeof icon === 'string' && icon.length <= 12000 && /^data:image\/png;base64,iVBORw0KGgo[A-Za-z0-9+/]+=*$/.test(icon))
      send({ type:'siteIcon', tabId:id, documentRevision, url, icon });
  } catch { /* Icons are optional; never surface their URLs in notifications. */ }
}

// Do not forward the query, fragment, user info, a local host or an IP. The
// fixed provider gets only the path shown in the second confirmation step.
function translationUrl(url, {source, target}) {
  const value = new URL(url);
  const host = value.hostname;
  if (value.protocol !== 'https:' || !host.includes('.') || host.endsWith('.') || isIP(host) || host.includes(':') ||
      /^(?:https:\/\/)[^/?#]*@/i.test(url) || /(?:^|\.)(localhost|internal|local|home|lan|test|invalid|example|localdomain|onion|arpa|corp|private|intranet|alt|appassets\.androidplatform\.net)$/.test(host) ||
      !['zh-CN','zh-TW','en','ja'].includes(target) || source !== url.split(/[?#]/, 1)[0] || source.length > 1600)
    throw new Error('请确认当前公开 HTTPS 网址和翻译语言');
  const dest = new URL('https://translate.google.com/translate');
  dest.searchParams.set('sl', 'auto'); dest.searchParams.set('tl',target); dest.searchParams.set('u',source);
  return dest.href;
}

// Inspect raster dimensions before handing the user's chosen file to the
// decoder. A compressed image's byte length alone does not bound decoded RAM.
function dimensions(data) {
  const bounded = (w,h) => w > 0 && h > 0 && w <= 16384 && h <= 16384 && w*h <= 32000000;
  if (data.length < 24) return false;
  if (data.subarray(0,8).toString('hex') === '89504e470d0a1a0a' && data.toString('ascii',12,16) === 'IHDR')
    return bounded(data.readUInt32BE(16),data.readUInt32BE(20));
  if (data.readUInt16BE(0) !== 0xffd8) return false;
  for (let i=2; i+4<data.length;) {
    if (data[i++] !== 0xff) return false;
    while (data[i] === 0xff) i++;
    const tag = data[i++];
    if (i+2>data.length || tag === 0xda || tag === 0xd9) return false;
    const len = data.readUInt16BE(i);
    if (len < 2 || i+len > data.length) return false;
    if ([0xc0,0xc1,0xc2].includes(tag)) return len >= 8 && bounded(data.readUInt16BE(i+5),data.readUInt16BE(i+3));
    i += len;
  }
  return false;
}
async function pickWallpaper(dialog, owner, nativeImage, isCurrent) {
  const choice = await dialog.showOpenDialog(owner, {title:'选择本机壁纸', properties:['openFile'],
    filters:[{ name:'JPEG 或 PNG 图片', extensions:['jpeg','jpg','png'] }]});
  if (choice.canceled || !choice.filePaths?.length || !isCurrent()) return null;
  let handle, image;
  try {
    handle = await fs.promises.open(choice.filePaths[0], 'r');
    const stat = await handle.stat();
    if (!stat.isFile() || stat.size < 24 || stat.size > imageLimit) throw new Error();
    const data = Buffer.alloc(stat.size);
    let offset = 0;
    while (offset < data.length) {
      const {bytesRead} = await handle.read(data, offset, data.length-offset, offset);
      if (!bytesRead) throw new Error();
      offset += bytesRead;
    }
    if (!dimensions(data)) throw new Error();
    if (!isCurrent()) return null;
    image = nativeImage.createFromBuffer(data);
    if (image.isEmpty()) throw new Error();
    const {width,height} = image.getSize();
    const side = width > height ? 'width' : 'height';
    for (const limit of [1600,1200,900,640]) {
      const resized = Math.max(width,height) > limit ? image.resize({[side]:limit,quality:'best'}) : image;
      const result = 'data:image/jpeg;base64,' + resized.toJPEG(82).toString('base64');
      if (result.length <= 700000) return result;
    }
  } catch { /* File names and raw system errors stay out of chrome and logs. */ }
  finally { await handle?.close().catch(()=>{}); }
  throw new Error('请选择不超过 12 MiB、3200 万像素的 JPEG 或 PNG 图片');
}
module.exports = { readArticle, requestIcon, translationUrl, dimensions, pickWallpaper };
