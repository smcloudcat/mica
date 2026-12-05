/* 禁止自动播放：媒体元素默认暂停，用户点过播放器之后才放行 */
(function () {
  var allowed = false;

  function guard(m) {
    if (!m || m.__micaGuard || allowed) return;
    m.__micaGuard = 1;
    try {
      if (m.hasAttribute && m.hasAttribute('autoplay')) m.removeAttribute('autoplay');
      m.autoplay = false;
      if (!m.paused) m.pause();
    } catch (e) {}
  }

  function scan() {
    if (allowed) return;
    var list = document.getElementsByTagName('video');
    for (var i = 0; i < list.length; i++) guard(list[i]);
    var audio = document.getElementsByTagName('audio');
    for (var j = 0; j < audio.length; j++) guard(audio[j]);
  }

  var scanTimer = 0;
  function scanSoon() {
    if (scanTimer || allowed) return;
    scanTimer = setTimeout(function () { scanTimer = 0; scan(); }, 200);
  }

  // 只有点在播放器上才算"用户想看"，普通滑动页面不算
  function allow(e) {
    var t = e.target;
    if (!t || !t.closest) return;
    if (t.closest('video,audio,[class*=player],[id*=player],[class*=video],[id*=video]')) {
      allowed = true;
    }
  }
  document.addEventListener('touchstart', allow, { capture: true, passive: true });
  document.addEventListener('mousedown', allow, { capture: true, passive: true });
  document.addEventListener('click', allow, { capture: true, passive: true });

  scan();
  document.addEventListener('DOMContentLoaded', scan, { once: true });
  try {
    new MutationObserver(scanSoon).observe(document.documentElement,
      { childList: true, subtree: true });
  } catch (e) {}
})();
