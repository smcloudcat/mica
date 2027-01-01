// One invocation, no page globals or event listeners. Only explicit actions may touch values.
((action, expectedUrl, focused, credential, submittedForm) => {
  const local = location.protocol === 'http:' && ['localhost', '127.0.0.1', '[::1]'].includes(location.hostname);
  if (window !== window.top || (location.protocol !== 'https:' && !local) || location.href !== expectedUrl) return null;
  const active = document.activeElement;
  if (focused && (active?.tagName !== 'INPUT' || !['text', 'email', 'tel', 'password'].includes(active.type))) return null;

  const visible = el => {
    if (!el.isConnected || el.disabled || el.readOnly || el.matches(':disabled') || el.closest('[inert], [aria-hidden="true"]')) return false;
    if (el.checkVisibility && !el.checkVisibility({ checkOpacity: true, checkVisibilityCSS: true })) return false;
    const rect = el.getBoundingClientRect();
    if (rect.width < 2 || rect.height < 2 || getComputedStyle(el).visibility !== 'visible') return false;
    if (!el.checkVisibility) {
      for (let p = el; p; p = p.parentElement) if (getComputedStyle(p).opacity === '0') return false;
    }
    return true;
  };
  const sameOrigin = url => {
    try {
      const target = new URL(url.trim() || location.href, document.baseURI);
      return target.protocol === location.protocol && target.origin === location.origin && !target.username && !target.password;
    } catch { return false; }
  };
  const attr = (el, name) => Element.prototype.getAttribute.call(el, name);
  const safeForm = form => !form || (sameOrigin(attr(form, 'action') || '') &&
    !Array.from(document.querySelectorAll('[formaction]')).some(el => el.form === form && !sameOrigin(attr(el, 'formaction') || '')));
  const autocomplete = el => (el.getAttribute('autocomplete') || '').toLowerCase().split(/\s+/);
  const identity = el => `${el.name} ${el.id} ${el.placeholder} ${el.getAttribute('aria-label') || ''}`;
  const eligible = el => !autocomplete(el).some(t => t === 'one-time-code' || t.startsWith('cc-')) &&
    !/\b(otp|cvv|cvc|pin|captcha)\b|验证码|动态码|支付密码/i.test(identity(el));
  const selectedForm = submittedForm || (focused && active.form);
  const inputs = selectedForm
    ? Array.from(Object.getOwnPropertyDescriptor(HTMLFormElement.prototype, 'elements').get.call(selectedForm)).filter(el => el.tagName === 'INPUT')
    : Array.from(document.querySelectorAll('input'));
  const first = focused ? active : inputs.find(el => el.type === 'password' && eligible(el) && visible(el));
  if (!first || !safeForm(first.form)) return null;
  const form = first.form;
  const fields = inputs.filter(el => el.form === form && eligible(el) && visible(el));
  const passwords = fields.filter(el => el.type === 'password');
  const fresh = passwords.filter(el => autocomplete(el).includes('new-password'));
  const current = passwords.filter(el => autocomplete(el).includes('current-password'));
  if (!passwords.length || passwords.length > 3 || current.length > 1 || fresh.length > 2) return null;
  const register = fresh.length > 0 || passwords.length > 1;
  const targets = passwords.filter(el => !current.includes(el));
  if (register && (targets.length > 2 || (!form && !fresh.length))) return null;
  const pass = register ? targets[0] : passwords[0];
  const users = fields.filter(el => ['text', 'email', 'tel'].includes(el.type));
  const before = users.filter(el => fields.indexOf(el) < fields.indexOf(passwords[0]));
  const user = users.find(el => autocomplete(el).includes('username')) ||
    before.find(el => /user|login|email|account|phone|账号|用户|邮箱|手机/i.test(identity(el))) ||
    (before.length === 1 ? before[0] : null);
  if (focused && active !== user && !passwords.includes(active)) return null;

  // The passive path ends here, before any access to a field's contents.
  if (action === 'hint') return { kind: register ? 'register' : 'login' };
  if (action === 'capture') {
    if (register && targets.length === 2 && pass.value !== targets[1].value) return { mismatch: true };
    return { username: user?.value || '', password: pass.value };
  }
  if (action !== 'fill' || !credential || register) return null;
  const setValue = (el, value, type) => {
    el.focus();
    // Focus and input handlers can synchronously replace the form or reveal the password field.
    if (location.href !== expectedUrl || el.type !== type || el.form !== form || !visible(el) || !safeForm(form) ||
        !eligible(el) || autocomplete(el).includes('new-password')) return false;
    Object.getOwnPropertyDescriptor(HTMLInputElement.prototype, 'value').set.call(el, value);
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
    return true;
  };
  const filledUser = !!(user && credential.username && setValue(user, credential.username, user.type));
  const filledPassword = (!user || !credential.username || filledUser) && setValue(pass, credential.password, 'password');
  return { filledUser, filledPassword, hasPasswordField: true };
})
