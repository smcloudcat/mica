/* 视频倍速：有视频在播时右下角出现倍速按钮 */
(function () {
  var RATES = [1, 1.25, 1.5, 2, 3];
  var idx = 0;
  try {
    var saved = parseFloat(Mica.load('video_speed'));
    if (saved > 0) {
      for (var i = 0; i < RATES.length; i++) if (RATES[i] === saved) idx = i;
    }
  } catch (e) {}

  var btn = null;
  var current = null;

  function ensureBtn() {
    if (btn) return btn;
    btn = document.createElement('div');
    btn.textContent = RATES[idx] + 'x';
    btn.style.cssText = [
      'position:fixed', 'right:12px', 'bottom:96px', 'z-index:2147483646',
      'padding:7px 12px', 'border-radius:999px',
      'background:rgba(18,22,30,.82)', 'color:#fff',
      'font:600 13px/1 -apple-system,BlinkMacSystemFont,sans-serif',
      'box-shadow:0 4px 14px rgba(0,0,0,.28)', 'backdrop-filter:blur(8px)',
      'user-select:none', '-webkit-user-select:none', 'cursor:pointer',
      'transition:opacity .15s'
    ].join(';');
    btn.addEventListener('click', function (e) {
      e.preventDefault();
      e.stopPropagation();
      idx = (idx + 1) % RATES.length;
      var r = RATES[idx];
      btn.textContent = r + 'x';
      try { Mica.store('video_speed', String(r)); } catch (err) {}
      applyAll(r);
      try { Mica.toast('Speed ' + r + 'x'); } catch (err) {}
    }, true);
    document.body.appendChild(btn);
    return btn;
  }

  function applyAll(r) {
    var v = document.getElementsByTagName('video');
    for (var i = 0; i < v.length; i++) {
      try { v[i].playbackRate = r; } catch (e) {}
    }
  }

  function refresh() {
    var vids = document.getElementsByTagName('video');
    var playing = null;
    for (var i = 0; i < vids.length; i++) {
      if (!vids[i].paused && vids[i].readyState > 2) { playing = vids[i]; break; }
    }
    if (playing) {
      current = playing;
      ensureBtn();
      btn.style.display = 'block';
      try { playing.playbackRate = RATES[idx]; } catch (e) {}
    } else if (btn) {
      btn.style.display = 'none';
    }
  }

  setInterval(refresh, 1200);
  document.addEventListener('DOMContentLoaded', refresh, { once: true });
})();
