const path = require('node:path');
const fs = require('node:fs');
const video = fs.readFileSync(path.join(__dirname,'../shared/video.js'),'utf8');
const guard = `(() => !document.querySelector('input:not([type="hidden"]), textarea, select, [contenteditable], iframe, object, embed') &&
  !document.pictureInPictureElement && !document.fullscreenElement &&
  Array.from(document.querySelectorAll('video,audio')).every(v=>v.paused || v.ended))()`;
function videoAction({command, seconds, duration}) {
  if (['sample','pip','fullscreen'].includes(command)) return {command};
  if (command==='seek' && Number.isFinite(seconds) && Number.isFinite(duration) && duration>=1 && duration<=604800 && seconds>=0 && seconds<duration)
    return {command,seconds,duration};
  throw new Error('无效的视频操作');
}
async function videoControl(wc, payload, current) {
  const action = videoAction(payload);
  const gesture = ['pip','fullscreen'].includes(action.command);
  let value;
  try {
    value = await wc.executeJavaScriptInIsolatedWorld(614,[{code:`(${video})(${JSON.stringify(action)})`}],gesture);
  } catch { if (gesture) throw new Error('播放器未允许此操作，请使用网页播放器按钮');return null; }
  if (!current()) return null;
  if (gesture) {
    if (value!==true) throw new Error('未找到可用视频，或此网页不支持该操作');
    return true;
  }
  if (!value || typeof value.playing!=='boolean' || !Number.isFinite(value.position) || !Number.isFinite(value.duration) ||
      value.duration<1 || value.duration>604800 || value.position<0 || value.position>value.duration) return null;
  return {position:value.position,duration:value.duration,playing:value.playing};
}
async function sleepTab(tab, payload, active, dispose) {
  const wc=tab?.view?.webContents;
  const valid=()=>tab && wc && !wc.isDestroyed() && tab.view?.webContents===wc && active() && active().id===payload.tabId && !active().isPrivate &&
    active()!==tab && !tab.isPrivate && !tab.pinned && !tab.loading && !tab.error && !tab.restored &&
    tab.documentRevision===payload.documentRevision && tab.url===payload.expectedUrl && tab.url===wc.getURL() && /^https?:\/\//.test(tab.url) &&
    !wc.isLoadingMainFrame() && !wc.isDevToolsOpened() && !wc.isCurrentlyAudible();
  if (!valid() || !await wc.executeJavaScriptInIsolatedWorld(615,[{code:guard}]) || !valid())
    throw new Error('该页正在使用、含表单或无法安全休眠');
  dispose(tab); tab.view=null; tab.restored=true; tab.visible=false;
}
module.exports={videoControl,videoAction,sleepTab};
