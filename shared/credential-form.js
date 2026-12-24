// Injected on explicit user request only to fill or read login form fields.
// Returns plain JS objects and never talks to the network.
(() => {
  if (globalThis.__micaCredentialForm) return 'ready';
  const visible = (el) => {
    if (!el || el.disabled || el.readOnly) return false;
    const style = getComputedStyle(el);
    if (style.display === 'none' || style.visibility === 'hidden') return false;
    return el.getClientRects().length > 0;
  };
  const pickFields = () => {
    const inputs = Array.from(document.querySelectorAll('input')).filter(visible);
    const pass = inputs.find(el => el.type === 'password') || null;
    let user = inputs.find(el => el.getAttribute('autocomplete') === 'username' && el.type !== 'password') || null;
    if (!user) {
      const candidates = inputs.filter(el => ['text', 'email', 'tel', 'search', ''].includes(el.type || 'text'));
      const before = pass
        ? candidates.filter(el => el.compareDocumentPosition(pass) & Node.DOCUMENT_POSITION_FOLLOWING)
        : candidates;
      const scored = (before.length ? before : candidates).map(el => {
        const hint = `${el.name} ${el.id} ${el.placeholder} ${el.getAttribute('aria-label') || ''}`.toLowerCase();
        return { el, score: /user|login|email|account|账号|用户|邮箱/.test(hint) ? 2 : 1 };
      }).sort((a, b) => b.score - a.score);
      user = scored[0]?.el || null;
    }
    return { user, pass };
  };
  const setValue = (el, value) => {
    el.focus();
    const proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
    const desc = Object.getOwnPropertyDescriptor(proto, 'value');
    if (desc && desc.set) desc.set.call(el, value); else el.value = value;
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  };
  globalThis.__micaCredentialForm = {
    fill(inputJson) {
      const cred = typeof inputJson === 'string' ? JSON.parse(inputJson) : inputJson;
      const { user, pass } = pickFields();
      let filledUser = false, filledPassword = false;
      if (user && typeof cred.username === 'string' && cred.username) { setValue(user, cred.username); filledUser = true; }
      if (pass && typeof cred.password === 'string') { setValue(pass, cred.password); filledPassword = true; }
      return { filledUser, filledPassword, hasPasswordField: !!pass };
    },
    capture() {
      const { user, pass } = pickFields();
      return { username: user ? String(user.value || '') : '', password: pass ? String(pass.value || '') : '' };
    },
  };
  return 'ready';
})();
