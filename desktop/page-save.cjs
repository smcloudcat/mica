const fs = require('node:fs/promises');
const { randomUUID } = require('node:crypto');
const path = require('node:path');
const MAX_BYTES = 64*1024*1024;
const pending = new WeakSet();
const capturing = new WeakSet();
function bounds(size) {
  const width=Math.ceil(size?.width),height=Math.ceil(size?.height);
  if (!(width>0 && width<=8192 && height>0 && height<=30000 && width*height<=24000000))
    throw new Error('网页太长或过宽，请缩小页面或改用 PDF');
  return {x:0,y:0,width,height,scale:1};
}
async function png(wc,current,attach,viewport=false) {
  const debuggerClient=wc.debugger;
  if (wc.isDevToolsOpened() || debuggerClient.isAttached())
    throw new Error(viewport?'请先结束当前网页调试再截图':'请先结束当前网页调试再保存长截图');
  // Browser panels detach the page view from the window. CDP screenshots only
  // render an attached view, so re-attach it just for this capture and let the
  // caller restore the panel layout afterwards.
  const release=typeof attach==='function'?attach():()=>{};
  let owned=false, timer;
  const detached=()=>{owned=false;};
  try {
    debuggerClient.attach();
    owned=true;
    debuggerClient.once('detach',detached);
    return await Promise.race([(async()=>{
      let clip;
      if (viewport) {
        if (!owned || !current()) throw new Error('网页已变化');
      } else {
        const {cssContentSize}=await debuggerClient.sendCommand('Page.getLayoutMetrics');
        if (!owned || !current()) throw new Error('网页已变化');
        clip=bounds(cssContentSize);
      }
      const options=viewport
        ? {format:'png',fromSurface:true,captureBeyondViewport:false}
        : {format:'png',fromSurface:true,captureBeyondViewport:true,clip};
      const shot=await debuggerClient.sendCommand('Page.captureScreenshot',options);
      if (!owned || !current() || !shot?.data || shot.data.length>MAX_BYTES*4/3) throw new Error('截图过大或网页已变化');
      const data=Buffer.from(shot.data,'base64');
      if (data.length<24 || data.subarray(0,8).toString('hex')!=='89504e470d0a1a0a' ||
          data.readUInt32BE(16)<1 || data.readUInt32BE(20)<1 || (!viewport && data.readUInt32BE(20)+1<clip.height))
        throw new Error(viewport?'网页截图不完整，请重试':'网页截图不完整，请试用 PDF');
      return data;
    })(),new Promise((_,reject)=>{timer=setTimeout(()=>reject(new Error('截图超时，请重试')),20000);})]);
  } finally {
    clearTimeout(timer); debuggerClient.removeListener('detach',detached);
    if (owned && !wc.isDestroyed() && debuggerClient.isAttached()) debuggerClient.detach();
    try { release(); } catch {}
  }
}
async function copyScreenshot(wc,current,attach) {
  if (capturing.has(wc)) throw new Error('请先完成当前截图');
  if (!current()) throw new Error('网页或格式无效');
  capturing.add(wc);
  try { return await png(wc,current,attach,true); }
  finally { capturing.delete(wc); }
}
async function savePage(wc,win,dialog,format,current,attach,options={}) {
  const viewport=options?.viewport===true;
  if (!['png','pdf'].includes(format) || !current() || (viewport && format!=='png')) throw new Error('网页或格式无效');
  if (pending.has(win) || capturing.has(wc)) throw new Error('请先完成当前保存');
  pending.add(win);
  let tmp, staged=false;
  try {
    const choice=await dialog.showSaveDialog(win,{title:format==='pdf'?'保存网页 PDF':viewport?'保存可见区域截图':'保存网页长截图',
      defaultPath:`Mica-${Date.now()}.${format}`,filters:[{name:format.toUpperCase(),extensions:[format]}],properties:['showOverwriteConfirmation']});
    if (choice.canceled || !choice.filePath) return false;
    if (!current() || path.extname(choice.filePath).toLowerCase()!=='.'+format) throw new Error('页面已切换或文件扩展名不正确');
    const data=format==='png'?await png(wc,current,attach,viewport):await wc.printToPDF({printBackground:true,pageSize:'A4'});
    if (!current() || !data?.length || data.length>MAX_BYTES || (format==='pdf' && data.toString('ascii',0,5)!=='%PDF-')) throw new Error('网页已变化或文件超过 64 MiB');
    tmp=path.join(path.dirname(choice.filePath),'.mica-'+randomUUID()+'.tmp');
    const file=await fs.open(tmp,'wx',0o600); staged=true;
    try { await file.writeFile(data); await file.sync(); } finally { await file.close(); }
    if (!current()) throw new Error('网页已变化，已中止保存');
    await fs.rename(tmp,choice.filePath); staged=false;
    return true;
  } catch (e) {
    if (e instanceof Error && /^[\u4e00-\u9fff]/.test(e.message)) throw e;
    throw new Error('无法保存网页，请检查保存位置或尝试其他格式');
  } finally { if (staged) await fs.unlink(tmp).catch(()=>{}); pending.delete(win); }
}
module.exports={savePage,copyScreenshot,bounds};
