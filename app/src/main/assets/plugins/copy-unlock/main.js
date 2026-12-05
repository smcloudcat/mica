/* 解除复制限制：清掉内联事件与全局拦截 */
(function () {
  var ATTRS = ['oncopy', 'oncut', 'onpaste', 'oncontextmenu', 'onselectstart', 'ondragstart', 'onmousedown'];
  function clean() {
    for (var i = 0; i < ATTRS.length; i++) {
      var els = document.querySelectorAll('[' + ATTRS[i] + ']');
      for (var j = 0; j < els.length; j++) {
        try { els[j].removeAttribute(ATTRS[i]); } catch (e) {}
      }
    }
    try {
      document.oncopy = null;
      document.oncontextmenu = null;
      document.onselectstart = null;
      document.body && (document.body.style.webkitUserSelect = 'text');
    } catch (e) {}
  }
  clean();
  document.addEventListener('DOMContentLoaded', clean, { once: true });
  // 页面可能在之后动态挂上限制，轻量轮询几次就够
  var n = 0;
  var t = setInterval(function () {
    clean();
    if (++n > 8) clearInterval(t);
  }, 700);
})();
