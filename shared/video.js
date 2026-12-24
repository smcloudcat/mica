// One self-contained expression, used in the page renderer on both platforms.
// Never inspect media URLs, frames, DRM keys, cookies or playback credentials.
(function micaVideo(options) {
  'use strict';
  const {command, seconds, duration} = options || {};
  const videos = document.querySelectorAll('video');
  let best = null, score = -1;
  for (let i=0; i<Math.min(videos.length,64); i++) {
    const v = videos[i];
    if (v.error || v.readyState < 1 || !v.videoWidth || !v.videoHeight || v.srcObject) continue;
    const playing = !v.paused && !v.ended;
    const area = v.videoWidth * v.videoHeight;
    const rank = (playing ? 1e10 : 0) + (document.fullscreenElement?.contains(v) ? 1e11 : 0) + Math.min(area,1e9);
    if (rank > score) { best=v; score=rank; }
  }
  const v = best;
  if (!v) return null;
  if (command === 'fullscreen') {
    if (document.fullscreenElement) return true;
    if (!document.fullscreenEnabled || !v.requestFullscreen) return false;
    return v.requestFullscreen().then(()=>true,()=>false);
  }
  if (command === 'pip') {
    if (!document.pictureInPictureEnabled || v.disablePictureInPicture || !v.requestPictureInPicture) return false;
    return v.requestPictureInPicture().then(()=>true,()=>false);
  }
  const length = v.duration;
  if (!Number.isFinite(length) || length < 1 || length > 604800 || !Number.isFinite(v.currentTime)) return null;
  if (command === 'seek' || command === 'skip') {
    if (!Number.isFinite(seconds) || (command === 'skip' ? Math.abs(seconds)!==10 :
        !Number.isFinite(duration) || Math.abs(length-duration)>1.5 || seconds<0 || seconds>=length)) return null;
    const at = command === 'seek' ? seconds : Math.max(0, Math.min(length-0.1,v.currentTime+seconds));
    let allowed = false;
    for (let i=0; i<v.seekable.length; i++) if (v.seekable.start(i)<=at && at<=v.seekable.end(i)) allowed=true;
    if (!allowed) return null;
    v.currentTime = at;
  } else if (command !== 'sample') return null;
  return { position:v.currentTime, duration:length, playing:!v.paused && !v.ended };
})
