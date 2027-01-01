((report, read, enabled = () => true) => {
  const local = location.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname);
  if (window !== window.top || (location.protocol !== 'https:' && !local)) return;
  let gesture = -10000, last = -10000;
  const now = () => performance.now();
  const mark = event => { if (event.isTrusted) gesture = now(); };
  document.addEventListener('pointerdown', mark, true);
  document.addEventListener('keydown', mark, true);
  function capture(event, form) {
    if (!enabled() || !event.isTrusted || document.visibilityState !== 'visible' || !document.hasFocus() ||
        now() - gesture > 3000 || now() - last < 700) return;
    const hint = read('hint', location.href, false, null, form);
    if (!hint) return;
    const data = read('capture', location.href, false, null, form);
    if (!data || data.mismatch || typeof data.username !== 'string' || !data.username.trim() || data.username.length > 200 ||
        typeof data.password !== 'string' || !data.password || data.password.length > 512) return;
    last = now();
    report({ url: location.href, kind: hint.kind, username: data.username.trim(), password: data.password });
  }
  document.addEventListener('submit', event => capture(event, event.target), true);
  document.addEventListener('click', event => {
    if (!event.isTrusted) return;
    gesture = now();
    const button = event.target instanceof Element ? event.target.closest('button, input[type="submit"], [role="button"]') : null;
    if (!button || button.disabled || button.getAttribute('aria-disabled') === 'true') return;
    // Real submit controls are handled only after native form validation succeeds.
    if (button.type === 'submit' || button.type === 'image') return;
    const label = (button.textContent || button.getAttribute('aria-label') || '').trim();
    if (/^(?:log\s*in|sign\s*in|sign\s*up|register|create\s+account|登录|登陆|注册|创建账号|创建帐户)$/i.test(label))
      capture(event, button.form || button.closest('form'));
  }, true);
})
